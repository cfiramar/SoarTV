package io.soartv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Visionary 4K Screensaver Horological, Weather, and Style-Matched Caption Renderer.
 *
 * <p><b>Why:</b> Eliminates the cramped single-corner layout, muddy drop shadows, flat dark boxes,
 * and generic fallback fonts across all 9 curated SoarTV screensaver styles. Encapsulates all 9
 * distinct living-room design languages, placement-aware optical scrims, 6-position anchor overrides,
 * graceful toggle-off reflow, and two-tier style-matched captions in one zero-allocation OOP engine
 * shared by both live {@link DreamView} and {@link SettingsScreenRenderer} previews.
 *
 * <p><b>What:</b>
 * <ul>
 *   <li>Pure static layout, time parsing, placement resolution, and caption helpers safe for headless JVM tests.</li>
 *   <li>Zero-per-frame-allocation Canvas drawing across all 9 styles: {@code Crystal Glass} ({@code liquid_glass}),
 *       {@code Glass Atelier} ({@code frosted_card}), {@code Horizon Pill} ({@code frosted_pill}),
 *       {@code Monograph Serif} ({@code modern_serif}), {@code Kinetic Stack} ({@code stacked}),
 *       {@code Atelier Outline} ({@code outline}), {@code Solari Split-Flap} ({@code split_flap}),
 *       {@code Chrono Swiss} ({@code digital_mono}), and {@code Whisper Air} ({@code minimal}).</li>
 *   <li>Pluggable {@link GlassSurfacePainter} and {@link CrystalTextPainter} callbacks so {@link DreamView}
 *       drives live AGSL {@link Shaders#SAVER_LIQUID} &amp; {@link Shaders#GLASS_TEXT} refraction at 60fps
 *       while Settings previews and API &lt; 33 devices use high-craft optical glass Canvas fallbacks.</li>
 * </ul>
 */
public final class ScreensaverOverlayRenderer {

    // Canonical style IDs (100% OTA backwards-compatible with Prefs.SAVER_CLOCK_STYLES — 14 curated designs)
    public static final String STYLE_CRYSTAL_GLASS = "liquid_glass";
    public static final String STYLE_GLASS_ATELIER = "frosted_card";
    public static final String STYLE_HORIZON_PILL = "frosted_pill";
    public static final String STYLE_MONOGRAPH_SERIF = "modern_serif";
    public static final String STYLE_KINETIC_STACK = "stacked";
    public static final String STYLE_ATELIER_OUTLINE = "outline";
    public static final String STYLE_SOLARI_FLAP = "split_flap";
    public static final String STYLE_CHRONO_SWISS = "digital_mono";
    public static final String STYLE_WHISPER_AIR = "minimal";
    public static final String STYLE_BAUHAUS_DIAL = "bauhaus_dial";
    public static final String STYLE_GALLERY_PLAQUE = "gallery_plaque";
    public static final String STYLE_AMBER_STUDIO = "amber_studio";
    public static final String STYLE_EDITORIAL_BOLD = "editorial_bold";
    public static final String STYLE_LIQUID_TOTEM = "vertical_monolith";

    /** Tuned Kyoto zen display scale (px at 1080p) and tight display tracking for Whisper Air. */
    public static final float WHISPER_AIR_CLOCK_PX = 116f;
    public static final float WHISPER_AIR_LETTER_SPACING = -0.045f;

    /** Returns the left X coordinate that horizontally centers {@code sublineW} inside {@code [blockLeft, blockLeft + blockW]}. */
    public static float computeCenteredSublineX(float blockLeft, float blockW, float sublineW) {
        return blockLeft + (blockW - sublineW) * 0.5f;
    }

    // Canonical position IDs (Prefs.SAVER_CLOCK_POSITIONS)
    public static final String POS_AUTO = "auto";
    public static final String POS_TOP_RIGHT = "top_right";
    public static final String POS_TOP_LEFT = "top_left";
    public static final String POS_BOTTOM_RIGHT = "bottom_right";
    public static final String POS_BOTTOM_LEFT = "bottom_left";
    public static final String POS_TOP_CENTER = "top_center";

    // Horological color tokens (museum ivory, champagne gold, Braun vermilion, Solari cream, tungsten amber, ice blue)
    private static final int IVORY_PRIMARY = 0xFCFBF7EE;
    private static final int IVORY_SECONDARY = 0xF2FAF6EC;
    private static final int IVORY_MUTED = 0xDCFAF6EC;
    private static final int IVORY_RULE = 0xC8F0E2C4;
    private static final int CHAMPAGNE_GOLD = 0xFFDFC89F;
    private static final int CHAMPAGNE_BORDER = 0x58D8BF92;
    private static final int CHAMPAGNE_INNER = 0x48D8BF92;
    private static final int BRAUN_VERMILION = 0xFFEF6C35;
    private static final int SOLARI_CREAM = 0xFFF5F1E6;
    private static final int SOLARI_AMBER = 0xFFE8B86D;
    private static final int SOLARI_MUTED = 0xC4F5F1E6;
    private static final int TUNGSTEN_AMBER = 0xFFFFBA60;
    private static final int TUNGSTEN_CREAM = 0xFFF7EFE4;
    private static final int TUNGSTEN_MUTED = 0xC8FFCC86;
    private static final int TOTEM_ICE = 0xFFCFE4FA;
    private static final int TOTEM_TICK = 0xB8A6D2FF;

    // Reference 1920x1080 base margins
    private static final float BASE_MARGIN_X = 76f;
    private static final float BASE_MARGIN_TOP = 62f;
    private static final float BASE_MARGIN_BOTTOM = 56f;

    /** Callback allowing {@link DreamView} to paint cards/pills via live AGSL {@link Shaders#SAVER_LIQUID}. */
    public interface GlassSurfacePainter {
        void drawGlass(Canvas c, RectF rect, float radius, int tintArgb, float specular, float refractionPx, float alpha);
    }

    /** Callback allowing {@link DreamView} to paint Crystal Glass digits via live AGSL {@link Shaders#GLASS_TEXT}. */
    public interface CrystalTextPainter {
        /** Returns true if AGSL crystal text was rendered; false falls back to crisp optical Canvas crystal. */
        boolean drawCrystalTime(Canvas c, String timeDigits, float anchorX, float baselineY, int align, float fontSizePx, float alpha);
    }

    /** Parsed time components separating digits from optional AM/PM indicator for clean 12h &amp; 24h layouts. */
    public static final class TimeParts {
        public final String digits;
        public final String hour;
        public final String minute;
        public final String ampm;

        public TimeParts(String digits, String hour, String minute, String ampm) {
            this.digits = digits;
            this.hour = hour;
            this.minute = minute;
            this.ampm = ampm;
        }
    }

    /** Two-tier style-matched caption data (Location/Artwork Title + quiet Artist attribution without "Photo by"). */
    public static final class CaptionPair {
        public final String primary;
        public final String secondary;

        public CaptionPair(String primary, String secondary) {
            this.primary = primary != null ? primary : "";
            this.secondary = secondary != null ? secondary : "";
        }

        public boolean isEmpty() {
            return primary.isEmpty() && secondary.isEmpty();
        }
    }

    /** Mutable reusable snapshot passed into draw methods so zero allocations occur per frame. */
    public static final class OverlayState {
        public String style = STYLE_CRYSTAL_GLASS;
        public String positionPref = POS_AUTO;
        public String clockText = "16:42";
        public String dateLong = "Monday, December 28";
        public String dateShort = "Mon, Dec 28";
        public String weekdayShort = "MON";
        public String dayMonthShort = "28 DEC";
        public String worldCode = "NYC";
        public String worldTime = "09:42";
        public boolean hasWeather = false;
        public String weatherIcon = "sunny";
        public String tempText = "";
        public String conditionText = "";
        public String highText = "";
        public String lowText = "";
        public boolean showClock = true;
        public boolean showDate = true;
        public boolean showWeather = true;
        public boolean showWorldClock = true;
        public boolean showArtist = true;
        public boolean showLocation = true;
        public String captionPrimary = "";
        public String captionSecondary = "";
        public String nowPlayingText = "";
        public float lightClock = 0.35f;
        public float lightCaption = 0.35f;
        public boolean isPreview = false;
    }

    // -------------------------------------------------------------------------
    // MARK: - Pure Static Domain Helpers (Headless JVM Test-Safe)
    // -------------------------------------------------------------------------

    /** Normalizes legacy or unknown style names to one of the 9 canonical horological style IDs. */
    public static String normalizeStyle(String rawStyle) {
        if (rawStyle == null || rawStyle.trim().isEmpty()) return STYLE_CRYSTAL_GLASS;
        String s = rawStyle.trim().toLowerCase(Locale.ROOT);
        if ("editorial".equals(s)) return STYLE_KINETIC_STACK;
        if ("classic".equals(s)) return STYLE_HORIZON_PILL;
        for (String valid : Prefs.SAVER_CLOCK_STYLES) {
            if (valid.equals(s)) return valid;
        }
        return STYLE_CRYSTAL_GLASS;
    }

    /** Returns each style's signature default placement when Position is set to {@code "auto"}. */
    public static String defaultPositionForStyle(String rawStyle) {
        String s = normalizeStyle(rawStyle);
        if (STYLE_CRYSTAL_GLASS.equals(s) || STYLE_EDITORIAL_BOLD.equals(s)) return POS_TOP_CENTER;
        if (STYLE_GALLERY_PLAQUE.equals(s)) return POS_TOP_LEFT;
        if (STYLE_HORIZON_PILL.equals(s) || STYLE_WHISPER_AIR.equals(s) || STYLE_AMBER_STUDIO.equals(s)) {
            return POS_BOTTOM_RIGHT;
        }
        return POS_TOP_RIGHT;
    }

    /** Returns true if this clock style renders its own high-contrast card, glass slab, or hardware housing. */
    public static boolean isCardClockStyle(String rawStyle) {
        String s = normalizeStyle(rawStyle);
        return STYLE_GLASS_ATELIER.equals(s)
                || STYLE_HORIZON_PILL.equals(s)
                || STYLE_SOLARI_FLAP.equals(s)
                || STYLE_BAUHAUS_DIAL.equals(s)
                || STYLE_GALLERY_PLAQUE.equals(s)
                || STYLE_AMBER_STUDIO.equals(s)
                || STYLE_LIQUID_TOTEM.equals(s);
    }

    /** Returns true if this style encloses its artwork caption in a dedicated dark/glass plaque. */
    public static boolean isBoxedCaptionStyle(String rawStyle) {
        String s = normalizeStyle(rawStyle);
        return STYLE_GLASS_ATELIER.equals(s)
                || STYLE_SOLARI_FLAP.equals(s)
                || STYLE_GALLERY_PLAQUE.equals(s)
                || STYLE_AMBER_STUDIO.equals(s)
                || STYLE_LIQUID_TOTEM.equals(s);
    }

    /** Resolves readability demand {@code [0, 1]} for a given screen anchor from a 5-zone {@link Backdrop} array. */
    public static float resolveZoneDemand(float[] zones, String pos, float fallback) {
        if (zones == null || zones.length < Backdrop.ZONE_COUNT) {
            return Math.max(0f, Math.min(1f, Float.isNaN(fallback) ? 0.35f : fallback));
        }
        int idx;
        if (POS_TOP_CENTER.equals(pos)) idx = Backdrop.ZONE_TOP_CENTER;
        else if (POS_TOP_LEFT.equals(pos)) idx = Backdrop.ZONE_TOP_LEFT;
        else if (POS_BOTTOM_RIGHT.equals(pos)) idx = Backdrop.ZONE_BOTTOM_RIGHT;
        else if (POS_BOTTOM_LEFT.equals(pos)) idx = Backdrop.ZONE_BOTTOM_LEFT;
        else idx = Backdrop.ZONE_TOP_RIGHT;
        float v = zones[idx];
        return Math.max(0f, Math.min(1f, Float.isNaN(v) ? fallback : v));
    }

    /** Smoothly adapts smoked glass opacity between airy dark-scene translucency and rich bright-scene contrast. */
    public static int computeAdaptiveGlassTint(int rgb24, float minAlpha, float maxAlpha, float demand) {
        float t = smoothstep(0.14f, 0.92f, demand);
        float a = minAlpha + (maxAlpha - minAlpha) * t;
        int alphaByte = Math.round(Math.max(0f, Math.min(1f, a)) * 255f);
        return (alphaByte << 24) | (rgb24 & 0x00FFFFFF);
    }

    /** Computes clockwise analog watch hand angles in degrees ({@code out[0]=hourDeg, out[1]=minuteDeg}). */
    public static void computeAnalogAngles(TimeParts tp, float[] outDegrees) {
        if (outDegrees == null || outDegrees.length < 2) return;
        int h = 10, m = 10;
        if (tp != null) {
            try { h = Integer.parseInt(tp.hour.replaceAll("\\D+", "")); } catch (RuntimeException ignored) {}
            try { m = Integer.parseInt(tp.minute.replaceAll("\\D+", "")); } catch (RuntimeException ignored) {}
        }
        h = ((h % 12) + 12) % 12;
        m = ((m % 60) + 60) % 60;
        outDegrees[0] = (h + m / 60f) * 30f;
        outDegrees[1] = m * 6f;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = Math.max(0f, Math.min(1f, (x - edge0) / Math.max(0.0001f, edge1 - edge0)));
        return t * t * (3f - 2f * t);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * Math.max(0f, Math.min(1f, t));
    }

    /** Resolves the active clock placement from the style and optional user position override. */
    public static String resolveEffectivePosition(String rawStyle, String positionPref) {
        if (positionPref != null) {
            String p = positionPref.trim().toLowerCase(Locale.ROOT);
            if (POS_TOP_RIGHT.equals(p) || POS_TOP_LEFT.equals(p)
                    || POS_BOTTOM_RIGHT.equals(p) || POS_BOTTOM_LEFT.equals(p)
                    || POS_TOP_CENTER.equals(p)) {
                return p;
            }
        }
        return defaultPositionForStyle(rawStyle);
    }

    /**
     * Resolves the non-colliding caption corner so overriding the clock to {@code bottom_left}
     * automatically shifts the artwork caption cleanly to {@code bottom_right}.
     */
    public static String resolveCaptionCorner(String effectiveClockPos) {
        return POS_BOTTOM_LEFT.equals(effectiveClockPos) ? POS_BOTTOM_RIGHT : POS_BOTTOM_LEFT;
    }

    /** Returns human-readable display name for a clock position preference. */
    public static String labelForClockPosition(String pos) {
        if (POS_TOP_RIGHT.equals(pos)) return "Top Right";
        if (POS_TOP_LEFT.equals(pos)) return "Top Left";
        if (POS_BOTTOM_RIGHT.equals(pos)) return "Bottom Right";
        if (POS_BOTTOM_LEFT.equals(pos)) return "Bottom Left";
        if (POS_TOP_CENTER.equals(pos)) return "Top Center";
        return "Auto (Style Default)";
    }

    /** Returns short concise description for a clock position preference. */
    public static String descriptionForClockPosition(String pos) {
        if (POS_TOP_RIGHT.equals(pos)) return "Classic upper-right gallery anchor";
        if (POS_TOP_LEFT.equals(pos)) return "Upper-left architectural balance";
        if (POS_BOTTOM_RIGHT.equals(pos)) return "Lower-right horizon anchor leaving skies open";
        if (POS_BOTTOM_LEFT.equals(pos)) return "Lower-left anchor (moves caption to bottom right)";
        if (POS_TOP_CENTER.equals(pos)) return "Monumental upper-center showcase";
        return "Uses each clock style's signature designer placement";
    }

    /** Splits formatted time text (e.g. {@code "16:42"} or {@code "4:42 PM"}) into clean components. */
    public static TimeParts parseTimeParts(String clockText) {
        if (clockText == null || clockText.trim().isEmpty()) {
            return new TimeParts("12:00", "12", "00", "");
        }
        String trimmed = clockText.trim();
        String upper = trimmed.toUpperCase(Locale.ROOT);
        String ampm = "";
        if (upper.endsWith("AM") || upper.endsWith("PM")) {
            ampm = upper.substring(upper.length() - 2);
            trimmed = trimmed.substring(0, trimmed.length() - 2).trim();
        } else if (upper.startsWith("AM ") || upper.startsWith("PM ")) {
            ampm = upper.substring(0, 2);
            trimmed = trimmed.substring(3).trim();
        }
        int colon = trimmed.indexOf(':');
        if (colon > 0 && colon + 1 < trimmed.length()) {
            String hh = trimmed.substring(0, colon).trim();
            String rest = trimmed.substring(colon + 1).trim();
            String mm = rest.length() >= 2 ? rest.substring(0, 2) : rest;
            String hhPad = (hh.length() == 1 && Character.isDigit(hh.charAt(0))) ? ("0" + hh) : hh;
            String digits = hh + ":" + mm;
            return new TimeParts(digits, hhPad, mm, ampm);
        }
        return new TimeParts(trimmed, "12", "00", ampm);
    }

    /**
     * Resolves clean two-tier gallery caption lines (Primary: Location/Title, Secondary: Artist without "Photo by").
     *
     * <p><b>Why:</b> Replaces the flat single shadowed line with balanced editorial hierarchy that adapts
     * cleanly to every toggle state and drops redundant {@code "Photo by "} clutter.
     */
    public static CaptionPair resolveCaptionPair(
            String category,
            String rawTitle,
            String rawArtist,
            String rawLocation,
            String rawBuilding,
            boolean showArtist,
            boolean showLocation) {
        String title = rawTitle != null ? rawTitle.trim() : "";
        String artist = rawArtist != null ? rawArtist.trim() : "";
        if (artist.regionMatches(true, 0, "Photo by ", 0, 9)) {
            artist = artist.substring(9).trim();
        }
        String loc = rawLocation != null ? rawLocation.trim() : "";
        String bld = rawBuilding != null ? rawBuilding.trim() : "";
        boolean isSubject = ScreensaverCatalog.isSubjectCategory(category);

        String primary = "";
        if (showLocation) {
            if (isSubject) {
                primary = !title.isEmpty() ? title : loc;
            } else {
                if (!bld.isEmpty() && !loc.isEmpty()) {
                    primary = loc.toLowerCase(Locale.ROOT).contains(bld.toLowerCase(Locale.ROOT))
                            ? loc : (bld + ", " + loc);
                } else if (!bld.isEmpty()) {
                    primary = bld;
                } else if (!loc.isEmpty()) {
                    primary = loc;
                } else {
                    primary = title;
                }
            }
        }
        String secondary = showArtist ? artist : "";
        return new CaptionPair(primary, secondary);
    }

    /** Populates locale-aware short/long date strings cleanly without throwing in headless JVM tests. */
    public static void populateDateFields(OverlayState st, long nowMillis) {
        if (st == null) return;
        Date d = new Date(nowMillis);
        Locale loc;
        try {
            loc = Ui.locale();
        } catch (Throwable ignored) {
            loc = Locale.US;
        }
        if (loc == null) loc = Locale.US;
        try {
            st.dateLong = Ui.date(nowMillis);
        } catch (Throwable ignored) {
            st.dateLong = new SimpleDateFormat("EEEE, MMMM d", loc).format(d);
        }
        st.dateShort = new SimpleDateFormat("EEE, MMM d", loc).format(d);
        st.weekdayShort = new SimpleDateFormat("EEE", loc).format(d).toUpperCase(loc);
        st.dayMonthShort = new SimpleDateFormat("d MMM", loc).format(d).toUpperCase(loc);
    }

    /** Parses world clock string formatted as {@code "NYC 09:42"} into {@code [code, time]}. */
    public static String[] splitWorldClock(String worldClockText) {
        if (worldClockText == null || worldClockText.trim().isEmpty()) return new String[] {"", ""};
        String t = worldClockText.trim();
        int sp = t.indexOf(' ');
        if (sp > 0 && sp + 1 < t.length()) {
            return new String[] {t.substring(0, sp).trim(), t.substring(sp + 1).trim()};
        }
        return new String[] {"", t};
    }

    /** Computes horizontal alignment mode for an anchor position ({@code -1=left, 0=center, +1=right}). */
    public static int alignForPosition(String effectivePos) {
        if (POS_TOP_LEFT.equals(effectivePos) || POS_BOTTOM_LEFT.equals(effectivePos)) return -1;
        if (POS_TOP_CENTER.equals(effectivePos)) return 0;
        return 1;
    }

    /** Returns whether an anchor position sits along the bottom horizon. */
    public static boolean isBottomPosition(String effectivePos) {
        return POS_BOTTOM_RIGHT.equals(effectivePos) || POS_BOTTOM_LEFT.equals(effectivePos);
    }

    /**
     * Computes top-left {@code (out[0], out[1])} for a content block of size {@code (blockW, blockH)}
     * inside {@code (boxL, boxT, boxW, boxH)} respecting margins and clamping cleanly inside viewport bounds.
     */
    public static void computeAnchorOrigin(
            String effectivePos,
            float boxL, float boxT, float boxW, float boxH,
            float marginX, float marginTop, float marginBottom,
            float blockW, float blockH,
            float[] out) {
        float x;
        float y;
        if (POS_TOP_LEFT.equals(effectivePos)) {
            x = boxL + marginX;
            y = boxT + marginTop;
        } else if (POS_BOTTOM_LEFT.equals(effectivePos)) {
            x = boxL + marginX;
            y = boxT + boxH - marginBottom - blockH;
        } else if (POS_BOTTOM_RIGHT.equals(effectivePos)) {
            x = boxL + boxW - marginX - blockW;
            y = boxT + boxH - marginBottom - blockH;
        } else if (POS_TOP_CENTER.equals(effectivePos)) {
            x = boxL + (boxW - blockW) * 0.5f;
            y = boxT + marginTop;
        } else {
            x = boxL + boxW - marginX - blockW;
            y = boxT + marginTop;
        }
        float minX = boxL + marginX * 0.5f;
        float maxX = Math.max(minX, boxL + boxW - marginX * 0.5f - blockW);
        float minY = boxT + marginTop * 0.5f;
        float maxY = Math.max(minY, boxT + boxH - marginBottom * 0.5f - blockH);
        out[0] = Math.max(minX, Math.min(maxX, x));
        out[1] = Math.max(minY, Math.min(maxY, y));
    }

    // -------------------------------------------------------------------------
    // MARK: - Instance Graphics State (Lazy Init, Zero Per-Frame Allocations)
    // -------------------------------------------------------------------------

    private boolean initialized;
    private Paint textPaint;
    private Paint subPaint;
    private Paint fillPaint;
    private Paint strokePaint;
    private Paint scrimPaint;
    private Paint outlineDstOutPaint;
    private TextPaint ellipsizePaint;
    private Rect boundsA;
    private Rect boundsB;
    private RectF rectA;
    private RectF rectB;
    private Path handPath;
    private Matrix scrimMatrix;
    private float[] anchorOut;
    private float[] analogAngles;

    // Cached placement-aware atmospheric scrims (rebuilt only on viewport/position/light-bucket changes)
    private Shader cachedClockScrim;
    private String cachedClockScrimKey = "";
    private Shader cachedCaptionScrim;
    private String cachedCaptionScrimKey = "";

    // Cached clean outer-contour Outline clock bitmap (eliminates variable-font contour overlaps with 0 per-frame alloc)
    private Bitmap cachedOutlineBitmap;
    private String cachedOutlineKey = "";
    private float cachedOutlineOffsetX;
    private float cachedOutlineOffsetY;

    // Cached fallback crystal gradient for Crystal Glass (API < 33 or Settings preview)
    private LinearGradient cachedCrystalGrad;
    private float cachedCrystalTop = Float.NaN;
    private float cachedCrystalBottom = Float.NaN;

    // Cached Solari tile & strip gradients
    private LinearGradient cachedSolariTileGrad;
    private float cachedSolariTileTop = Float.NaN;
    private float cachedSolariTileBot = Float.NaN;
    private LinearGradient cachedSolariStripGrad;
    private float cachedSolariStripTop = Float.NaN;
    private float cachedSolariStripBot = Float.NaN;

    // Cached Amber Studio housing gradient
    private LinearGradient cachedAmberGrad;
    private float cachedAmberTop = Float.NaN;
    private float cachedAmberBot = Float.NaN;

    // Cached fallback glass card gradient
    private LinearGradient cachedGlassGrad;
    private float cachedGlassTop = Float.NaN;
    private float cachedGlassBot = Float.NaN;
    private int cachedGlassTint = 0;

    public ScreensaverOverlayRenderer() {
    }

    private void ensureInit() {
        if (initialized) return;
        initialized = true;
        textPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        subPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        strokePaint.setStyle(Paint.Style.STROKE);
        scrimPaint = new Paint(Paint.DITHER_FLAG);
        outlineDstOutPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        outlineDstOutPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
        ellipsizePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        boundsA = new Rect();
        boundsB = new Rect();
        rectA = new RectF();
        rectB = new RectF();
        handPath = new Path();
        scrimMatrix = new Matrix();
        anchorOut = new float[2];
        analogAngles = new float[2];
    }

    /** Safely recycles cached outline glyph bitmap when host view detaches. */
    public void releaseBitmaps() {
        if (cachedOutlineBitmap != null && !cachedOutlineBitmap.isRecycled()) {
            cachedOutlineBitmap.recycle();
        }
        cachedOutlineBitmap = null;
        cachedOutlineKey = "";
    }

    private static Typeface safeFace(Typeface primary, Typeface fallback) {
        return primary != null ? primary : (fallback != null ? fallback : Typeface.DEFAULT);
    }

    private void resetText(Paint p, Typeface tf, float sizePx, int color, float letterSpacing, boolean tabular) {
        p.reset();
        p.setFlags(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setTypeface(tf != null ? tf : Typeface.DEFAULT);
        p.setTextSize(Math.max(1f, sizePx));
        p.setColor(color);
        p.setLetterSpacing(letterSpacing);
        if (tabular) {
            p.setFontFeatureSettings("'tnum', 'lnum'");
        }
    }

    private static int withAlpha(int argb, float mult) {
        int base = (argb >>> 24) & 0xFF;
        int out = Math.round(base * Math.max(0f, Math.min(1f, mult)));
        return (out << 24) | (argb & 0x00FFFFFF);
    }

    private static int blackAlpha(float a) {
        int v = Math.round(Math.max(0f, Math.min(1f, a)) * 255f);
        return v << 24;
    }

    private static float scrimStrength(float light, float base) {
        return Math.max(base - 0.10f, Math.min(0.76f, base + (light - 0.30f) * 0.85f));
    }

    /**
     * Applies a razor-tight optical micro-lift shadow (never a muddy halo) to open-air typography
     * scaling smoothly with background luminance + high-frequency detail demand.
     */
    private static void applyOpticalLift(Paint p, float demand, boolean largeDisplay, float alpha, float k) {
        float t = smoothstep(0.08f, 0.90f, demand);
        float a = lerp(0.32f, 0.84f, t) * Math.max(0f, Math.min(1f, alpha));
        float r = (largeDisplay ? 6.0f : 3.6f) * k;
        float dy = (largeDisplay ? 2.0f : 1.2f) * k;
        p.setShadowLayer(Math.max(1f, r), 0f, dy, blackAlpha(a));
    }

    // -------------------------------------------------------------------------
    // MARK: - Placement-Aware Atmospheric Optical Scrims (Luminance + Detail Adaptive)
    // -------------------------------------------------------------------------

    /**
     * Draws ultra-silky 5-stop wide-Gaussian luminance &amp; detail-aware cushions independently behind the
     * active clock anchor and artwork caption corner. Card clocks and boxed caption plaques receive only
     * whisper-light elevation breath (preventing dark corner clouds on bright studio photos), while open-air
     * typography receives calibrated smooth protection across bright skies, snowfields, and busy textures.
     */
    public void drawAtmosphericScrims(
            Canvas c,
            float boxL, float boxT, float boxW, float boxH,
            OverlayState st,
            float alpha) {
        if (c == null || st == null || boxW <= 0 || boxH <= 0 || alpha <= 0.004f) return;
        ensureInit();
        String style = normalizeStyle(st.style);
        String clockPos = resolveEffectivePosition(style, st.positionPref);
        String captionCorner = resolveCaptionCorner(clockPos);

        boolean hasAnyClockElement = st.showClock || st.showDate || (st.showWeather && st.hasWeather) || st.showWorldClock;
        boolean hasCaption = (!st.captionPrimary.isEmpty() || !st.captionSecondary.isEmpty());

        if (hasAnyClockElement) {
            int lightBucket = Math.round(Math.max(0f, Math.min(1f, st.lightClock)) * 16f);
            boolean isCardStyle = isCardClockStyle(style);
            boolean isDelicateOpen = STYLE_MONOGRAPH_SERIF.equals(style) || STYLE_WHISPER_AIR.equals(style)
                    || STYLE_KINETIC_STACK.equals(style) || STYLE_EDITORIAL_BOLD.equals(style);
            String modeTag = isCardStyle ? "c" : (isDelicateOpen ? "d" : "o");
            String key = Math.round(boxL) + ":" + Math.round(boxT) + ":" + Math.round(boxW) + ":" + Math.round(boxH)
                    + ":" + clockPos + ":" + modeTag + ":" + lightBucket;
            if (!key.equals(cachedClockScrimKey) || cachedClockScrim == null) {
                cachedClockScrimKey = key;
                float demand = lightBucket / 16f;
                float t = smoothstep(0.08f, 0.92f, demand);
                float peak = isCardStyle ? lerp(0.04f, 0.18f, t)
                        : (isDelicateOpen ? lerp(0.16f, 0.68f, t) : lerp(0.14f, 0.60f, t));
                float cx = POS_TOP_CENTER.equals(clockPos) ? (boxL + boxW * 0.5f)
                        : ((POS_TOP_LEFT.equals(clockPos) || POS_BOTTOM_LEFT.equals(clockPos)) ? boxL : (boxL + boxW));
                float cy = isBottomPosition(clockPos) ? (boxT + boxH) : boxT;
                float r = boxW * (POS_TOP_CENTER.equals(clockPos) ? 0.66f : 0.64f);
                float sy = POS_TOP_CENTER.equals(clockPos) ? 0.50f : 0.54f;
                RadialGradient rg = new RadialGradient(cx, cy, Math.max(1f, r),
                        new int[] {
                                blackAlpha(peak),
                                blackAlpha(peak * 0.78f),
                                blackAlpha(peak * 0.44f),
                                blackAlpha(peak * 0.14f),
                                0
                        },
                        new float[] {0f, 0.34f, 0.60f, 0.82f, 1f}, Shader.TileMode.CLAMP);
                scrimMatrix.reset();
                scrimMatrix.setScale(1.0f, sy, cx, cy);
                rg.setLocalMatrix(scrimMatrix);
                cachedClockScrim = rg;
            }
            scrimPaint.setShader(cachedClockScrim);
            scrimPaint.setAlpha(Math.round(255f * Math.max(0f, Math.min(1f, alpha))));
            c.drawRect(boxL, boxT, boxL + boxW, boxT + boxH, scrimPaint);
            scrimPaint.setShader(null);
        }

        if (hasCaption) {
            int capBucket = Math.round(Math.max(0f, Math.min(1f, st.lightCaption)) * 16f);
            boolean boxedCap = isBoxedCaptionStyle(style);
            String cKey = Math.round(boxL) + ":" + Math.round(boxT) + ":" + Math.round(boxW) + ":" + Math.round(boxH)
                    + ":" + captionCorner + ":" + (boxedCap ? "b" : "u") + ":" + capBucket;
            if (!cKey.equals(cachedCaptionScrimKey) || cachedCaptionScrim == null) {
                cachedCaptionScrimKey = cKey;
                float demand = capBucket / 16f;
                float t = smoothstep(0.08f, 0.92f, demand);
                float capPeak = boxedCap ? lerp(0.02f, 0.13f, t) : lerp(0.16f, 0.64f, t);
                float cx = POS_BOTTOM_RIGHT.equals(captionCorner) ? (boxL + boxW) : boxL;
                float cy = boxT + boxH;
                float r = boxW * 0.60f;
                RadialGradient rg = new RadialGradient(cx, cy, Math.max(1f, r),
                        new int[] {
                                blackAlpha(capPeak),
                                blackAlpha(capPeak * 0.74f),
                                blackAlpha(capPeak * 0.40f),
                                blackAlpha(capPeak * 0.13f),
                                0
                        },
                        new float[] {0f, 0.32f, 0.58f, 0.82f, 1f}, Shader.TileMode.CLAMP);
                scrimMatrix.reset();
                scrimMatrix.setScale(1.0f, 0.40f, cx, cy);
                rg.setLocalMatrix(scrimMatrix);
                cachedCaptionScrim = rg;
            }
            scrimPaint.setShader(cachedCaptionScrim);
            scrimPaint.setAlpha(Math.round(255f * Math.max(0f, Math.min(1f, alpha))));
            c.drawRect(boxL, boxT, boxL + boxW, boxT + boxH, scrimPaint);
            scrimPaint.setShader(null);
        }
    }

    // -------------------------------------------------------------------------
    // MARK: - Glass Surface Helper (AGSL SAVER_LIQUID + Optical Fallback)
    // -------------------------------------------------------------------------

    private void drawGlassSurface(
            Canvas c,
            RectF rect,
            float radius,
            int tintArgb,
            float specular,
            float refractionPx,
            float alpha,
            float k,
            GlassSurfacePainter customGlass) {
        if (customGlass != null) {
            customGlass.drawGlass(c, rect, radius, tintArgb, specular, refractionPx, alpha);
            return;
        }
        // Optical frosted glass fallback (Settings previews & API < 33): subtle vertical luminance shift + specular top-left rim
        if (cachedGlassGrad == null
                || cachedGlassTop != rect.top || cachedGlassBot != rect.bottom || cachedGlassTint != tintArgb) {
            cachedGlassTop = rect.top;
            cachedGlassBot = rect.bottom;
            cachedGlassTint = tintArgb;
            int a = (tintArgb >>> 24) & 0xFF;
            int r = (tintArgb >>> 16) & 0xFF;
            int g = (tintArgb >>> 8) & 0xFF;
            int b = tintArgb & 0xFF;
            int topCol = (Math.min(255, Math.round(a * 1.08f)) << 24)
                    | (Math.min(255, r + 14) << 16) | (Math.min(255, g + 16) << 8) | Math.min(255, b + 20);
            int midCol = (Math.max(0, Math.round(a * 0.86f)) << 24) | (r << 16) | (g << 8) | b;
            int botCol = (Math.min(255, Math.round(a * 1.04f)) << 24)
                    | (Math.min(255, r + 8) << 16) | (Math.min(255, g + 10) << 8) | Math.min(255, b + 14);
            cachedGlassGrad = new LinearGradient(rect.left, rect.top, rect.left, rect.bottom,
                    new int[] {topCol, midCol, botCol}, new float[] {0f, 0.52f, 1f}, Shader.TileMode.CLAMP);
        }
        fillPaint.setShader(cachedGlassGrad);
        fillPaint.setAlpha(Math.round(255f * alpha));
        c.drawRoundRect(rect, radius, radius, fillPaint);
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);

        // Crisp top-left specular rim highlight
        strokePaint.setShader(null);
        strokePaint.setStrokeWidth(Math.max(1f, 1.25f * k));
        strokePaint.setColor(withAlpha(0x4EFFFFFF, alpha));
        c.drawRoundRect(rect, radius, radius, strokePaint);
    }

    // -------------------------------------------------------------------------
    // MARK: - Crystal Glass Anchor Calculation (Shared With DreamView.makeGlass)
    // -------------------------------------------------------------------------

    /**
     * Computes exact {@code (anchorX, baselineY, fontSizePx, align)} for the Crystal Glass hero digits
     * so {@link DreamView} builds its AGSL {@link Shaders#GLASS_TEXT} slope/cover maps at pixel-exact coordinates.
     */
    public void computeCrystalGlassMetrics(
            float boxL, float boxT, float boxW, float boxH,
            OverlayState st,
            float[] outMetrics) {
        ensureInit();
        float k = boxW / 1920f;
        String pos = resolveEffectivePosition(STYLE_CRYSTAL_GLASS, st.positionPref);
        int align = alignForPosition(pos);
        TimeParts tp = parseTimeParts(st.clockText);
        float fontSize = 188f * k;
        resetText(textPaint, safeFace(Ui.outfitSemiBold, Ui.displaySemibold), fontSize, 0xFFFFFFFF, -0.028f, true);
        textPaint.getTextBounds(tp.digits, 0, tp.digits.length(), boundsA);
        float clockW = Math.max(1f, boundsA.width());
        float clockH = Math.max(1f, boundsA.height());

        boolean hasDate = st.showDate && st.dateLong != null && !st.dateLong.isEmpty();
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasIsland = hasWx || hasWorld;

        float eyebrowH = hasDate ? 24f * k : 0f;
        float eyebrowGap = hasDate ? 14f * k : 0f;
        float islandGap = hasIsland ? 20f * k : 0f;
        float islandH = hasIsland ? 46f * k : 0f;
        float blockW = Math.max(clockW, hasIsland ? 340f * k : clockW);
        float blockH = eyebrowH + eyebrowGap + clockH + islandGap + islandH;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                BASE_MARGIN_X * k, BASE_MARGIN_TOP * k, BASE_MARGIN_BOTTOM * k,
                blockW, blockH, anchorOut);

        float clockTopY = anchorOut[1] + eyebrowH + eyebrowGap;
        float anchorX;
        if (align < 0) anchorX = anchorOut[0];
        else if (align == 0) anchorX = anchorOut[0] + blockW * 0.5f;
        else anchorX = anchorOut[0] + blockW;

        outMetrics[0] = anchorX;
        outMetrics[1] = clockTopY - boundsA.top;
        outMetrics[2] = fontSize;
        outMetrics[3] = align;
        outMetrics[4] = clockTopY;
        outMetrics[5] = clockW;
        outMetrics[6] = clockH;
    }

    // -------------------------------------------------------------------------
    // MARK: - Master Clock + Weather + Date + World Clock Entry Point
    // -------------------------------------------------------------------------

    /**
     * Renders the complete horological timepiece (Time + Date + Weather + World Clock) for the active style
     * and placement inside {@code (boxL, boxT, boxW, boxH)}.
     */
    public void drawClockOverlay(
            Context ctx,
            Canvas c,
            float boxL, float boxT, float boxW, float boxH,
            OverlayState st,
            float alpha,
            GlassSurfacePainter glassPainter,
            CrystalTextPainter crystalPainter) {
        if (c == null || st == null || boxW <= 0f || boxH <= 0f || alpha <= 0.004f) return;
        ensureInit();
        float k = boxW / 1920f;
        String style = normalizeStyle(st.style);
        String pos = resolveEffectivePosition(style, st.positionPref);

        boolean hasAny = st.showClock || st.showDate || (st.showWeather && st.hasWeather) || st.showWorldClock;
        if (!hasAny) return;

        switch (style) {
            case STYLE_GLASS_ATELIER:
                drawGlassAtelier(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha, glassPainter);
                break;
            case STYLE_HORIZON_PILL:
                drawHorizonPill(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha, glassPainter);
                break;
            case STYLE_MONOGRAPH_SERIF:
                drawMonographSerif(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha);
                break;
            case STYLE_KINETIC_STACK:
                drawKineticStack(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha);
                break;
            case STYLE_ATELIER_OUTLINE:
                drawAtelierOutline(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha);
                break;
            case STYLE_SOLARI_FLAP:
                drawSolariSplitFlap(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha);
                break;
            case STYLE_CHRONO_SWISS:
                drawChronoSwiss(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha);
                break;
            case STYLE_WHISPER_AIR:
                drawWhisperAir(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha);
                break;
            case STYLE_BAUHAUS_DIAL:
                drawBauhausDial(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha, glassPainter);
                break;
            case STYLE_GALLERY_PLAQUE:
                drawGalleryPlaque(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha);
                break;
            case STYLE_AMBER_STUDIO:
                drawAmberStudio(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha);
                break;
            case STYLE_EDITORIAL_BOLD:
                drawEditorialBold(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha, glassPainter);
                break;
            case STYLE_LIQUID_TOTEM:
                drawLiquidTotem(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha, glassPainter);
                break;
            case STYLE_CRYSTAL_GLASS:
            default:
                drawCrystalGlass(ctx, c, boxL, boxT, boxW, boxH, k, pos, st, alpha, glassPainter, crystalPainter);
                break;
        }
    }

    // -------------------------------------------------------------------------
    // 01. CRYSTAL GLASS (liquid_glass) — Apple Spatial / visionOS Flagship
    // -------------------------------------------------------------------------

    private void drawCrystalGlass(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha,
            GlassSurfacePainter glassPainter, CrystalTextPainter crystalPainter) {
        int align = alignForPosition(pos);
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && st.dateLong != null && !st.dateLong.isEmpty();
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasIsland = hasWx || hasWorld;

        // Measure hero clock
        float fontSize = 188f * k;
        float clockW = 0f, clockH = 0f, clockTopOffset = 0f;
        if (st.showClock) {
            resetText(textPaint, safeFace(Ui.outfitSemiBold, Ui.displaySemibold), fontSize, 0xFFFFFFFF, -0.028f, true);
            textPaint.getTextBounds(tp.digits, 0, tp.digits.length(), boundsA);
            clockW = Math.max(1f, boundsA.width());
            clockH = Math.max(1f, boundsA.height());
            clockTopOffset = -boundsA.top;
            if (!tp.ampm.isEmpty()) {
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 26f * k, 0xCCFFFFFF, 0.08f, false);
                clockW += 10f * k + subPaint.measureText(tp.ampm);
            }
        }

        // Measure eyebrow date
        String dateUpper = hasDate ? st.dateLong.toUpperCase(Locale.ROOT) : "";
        float eyebrowW = 0f, eyebrowH = 0f;
        if (hasDate) {
            resetText(subPaint, safeFace(Ui.medium, Ui.regular), 18f * k, withAlpha(0xEBFFFFFF, alpha), 0.22f, false);
            eyebrowW = subPaint.measureText(dateUpper);
            eyebrowH = 22f * k;
        }

        // Measure floating Liquid Glass island (Weather + Condition | World Clock)
        float islandW = 0f, islandH = hasIsland ? 46f * k : 0f;
        float wxIconSize = 21f * k;
        float wxIconW = (hasWx && ctx != null) ? Symbols.width(ctx, st.weatherIcon, wxIconSize) : (hasWx ? wxIconSize : 0f);
        float wxTempW = 0f, wxCondW = 0f, worldCodeW = 0f, worldTimeW = 0f;
        if (hasWx) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 20f * k, 0xFFFFFFFF, -0.01f, true);
            wxTempW = subPaint.measureText(st.tempText);
            if (!st.conditionText.isEmpty()) {
                resetText(subPaint, safeFace(Ui.regular, Ui.medium), 16f * k, 0xD2FFFFFF, 0f, false);
                wxCondW = subPaint.measureText(st.conditionText);
            }
        }
        if (hasWorld) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 13f * k, 0xB0FFFFFF, 0.10f, false);
            worldCodeW = st.worldCode.isEmpty() ? 0f : subPaint.measureText(st.worldCode);
            resetText(subPaint, safeFace(Ui.medium, Ui.regular), 16f * k, 0xF5FFFFFF, 0.02f, true);
            worldTimeW = subPaint.measureText(st.worldTime);
        }
        if (hasIsland) {
            float contentW = 0f;
            if (hasWx) {
                contentW += wxIconW + 9f * k + wxTempW + (wxCondW > 0f ? 8f * k + wxCondW : 0f);
            }
            if (hasWx && hasWorld) {
                contentW += 36f * k; // divider + breathing room
            }
            if (hasWorld) {
                contentW += (worldCodeW > 0f ? worldCodeW + 7f * k : 0f) + worldTimeW;
            }
            islandW = contentW + 52f * k;
        }

        float eyebrowGap = (hasDate && (st.showClock || hasIsland)) ? 14f * k : 0f;
        float islandGap = (hasIsland && st.showClock) ? 20f * k : 0f;
        float blockW = Math.max(Math.max(clockW, eyebrowW), islandW);
        float blockH = eyebrowH + eyebrowGap + clockH + islandGap + islandH;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                BASE_MARGIN_X * k, BASE_MARGIN_TOP * k, BASE_MARGIN_BOTTOM * k,
                blockW, blockH, anchorOut);

        float curY = anchorOut[1];
        if (hasDate) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 18f * k, withAlpha(0xF5FFFFFF, alpha), 0.22f, false);
            applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
            float dx = alignedX(anchorOut[0], blockW, eyebrowW, align);
            c.drawText(dateUpper, dx, curY + 17f * k, subPaint);
            subPaint.clearShadowLayer();
            curY += eyebrowH + eyebrowGap;
        }

        if (st.showClock) {
            float anchorX = align < 0 ? anchorOut[0] : (align == 0 ? anchorOut[0] + blockW * 0.5f : anchorOut[0] + blockW);
            float baselineY = curY + clockTopOffset;
            boolean drewAgsl = crystalPainter != null
                    && crystalPainter.drawCrystalTime(c, tp.digits, anchorX, baselineY, align, fontSize, alpha);
            if (!drewAgsl) {
                // High-craft optical frosted crystal fallback (Settings preview & API < 33) with bright-sky smoked core
                resetText(textPaint, safeFace(Ui.outfitSemiBold, Ui.displaySemibold), fontSize, 0xFFFFFFFF, -0.028f, true);
                textPaint.getTextBounds(tp.digits, 0, tp.digits.length(), boundsA);
                float drawX = alignedX(anchorOut[0], blockW, clockW, align) - boundsA.left;
                float topY = baselineY + boundsA.top;
                float botY = baselineY + boundsA.bottom;
                if (cachedCrystalGrad == null || cachedCrystalTop != topY || cachedCrystalBottom != botY) {
                    cachedCrystalTop = topY;
                    cachedCrystalBottom = botY;
                    cachedCrystalGrad = new LinearGradient(drawX, topY, drawX, botY,
                            new int[] {0xE2FFFFFF, 0x94D8E6F4, 0x86DCE4EE, 0xDCFFFFFF},
                            new float[] {0f, 0.34f, 0.68f, 1f}, Shader.TileMode.CLAMP);
                }
                int smokedCore = computeAdaptiveGlassTint(0x0C1520, 0.0f, 0.36f, st.lightClock);
                if ((smokedCore >>> 24) > 4) {
                    textPaint.setShader(null);
                    textPaint.setColor(withAlpha(smokedCore, alpha));
                    c.drawText(tp.digits, drawX, baselineY, textPaint);
                }
                textPaint.setShader(cachedCrystalGrad);
                textPaint.setAlpha(Math.round(255f * alpha));
                c.drawText(tp.digits, drawX, baselineY, textPaint);
                textPaint.setShader(null);
                int counterRim = computeAdaptiveGlassTint(0x0A1018, 0.22f, 0.56f, st.lightClock);
                drawCleanOuterContour(c, tp.digits, safeFace(Ui.outfitSemiBold, Ui.displaySemibold),
                        fontSize, -0.028f, drawX, baselineY, 2.4f * k,
                        withAlpha(0xF6FFFFFF, alpha), 0, withAlpha(counterRim, alpha), k);
            }
            if (!tp.ampm.isEmpty()) {
                resetText(textPaint, safeFace(Ui.outfitSemiBold, Ui.displaySemibold), fontSize, 0xFFFFFFFF, -0.028f, true);
                textPaint.getTextBounds(tp.digits, 0, tp.digits.length(), boundsA);
                float drawX = alignedX(anchorOut[0], blockW, clockW, align) - boundsA.left;
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 26f * k, withAlpha(0xE0FFFFFF, alpha), 0.08f, false);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                c.drawText(tp.ampm, drawX + boundsA.right + 10f * k, baselineY - clockH * 0.56f, subPaint);
                subPaint.clearShadowLayer();
            }
            curY += clockH + islandGap;
        }

        if (hasIsland) {
            float ix = alignedX(anchorOut[0], blockW, islandW, align);
            rectA.set(ix, curY, ix + islandW, curY + islandH);
            int islandTint = computeAdaptiveGlassTint(0x0E1A28, 0.34f, 0.72f, st.lightClock);
            drawGlassSurface(c, rectA, islandH * 0.5f, islandTint, 0.72f, 10f * k, alpha, k, glassPainter);
            float cx = ix + 26f * k;
            float cy = rectA.centerY();
            if (hasWx) {
                if (ctx != null) {
                    Symbols.draw(ctx, c, st.weatherIcon, cx + wxIconW * 0.5f, cy, wxIconSize, withAlpha(0xF5FFFFFF, alpha));
                }
                cx += wxIconW + 9f * k;
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 20f * k, withAlpha(0xFAFFFFFF, alpha), -0.01f, true);
                c.drawText(st.tempText, cx, cy + Ui.halfCap(subPaint), subPaint);
                cx += wxTempW;
                if (wxCondW > 0f) {
                    cx += 8f * k;
                    resetText(subPaint, safeFace(Ui.regular, Ui.medium), 16f * k, withAlpha(0xD2FFFFFF, alpha), 0f, false);
                    c.drawText(st.conditionText, cx, cy + Ui.halfCap(subPaint), subPaint);
                    cx += wxCondW;
                }
            }
            if (hasWx && hasWorld) {
                cx += 18f * k;
                fillPaint.setShader(null);
                fillPaint.setColor(withAlpha(0x48FFFFFF, alpha));
                c.drawRect(cx, cy - 9f * k, cx + Math.max(1f, 1f * k), cy + 9f * k, fillPaint);
                cx += 18f * k;
            }
            if (hasWorld) {
                if (worldCodeW > 0f) {
                    resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 13f * k, withAlpha(0xB0FFFFFF, alpha), 0.10f, false);
                    c.drawText(st.worldCode, cx, cy + Ui.halfCap(subPaint), subPaint);
                    cx += worldCodeW + 7f * k;
                }
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 16f * k, withAlpha(0xF5FFFFFF, alpha), 0.02f, true);
                c.drawText(st.worldTime, cx, cy + Ui.halfCap(subPaint), subPaint);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 02. GLASS ATELIER (frosted_card) — Sculpted Liquid Glass Bento Card
    // -------------------------------------------------------------------------

    private void drawGlassAtelier(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha,
            GlassSurfacePainter glassPainter) {
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && !st.dateShort.isEmpty();
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasHeader = hasDate || hasWorld;
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();
        boolean hasHL = hasWx && !st.highText.isEmpty() && !st.lowText.isEmpty();

        float padX = 28f * k;
        float padTop = 24f * k;
        float padBot = 22f * k;
        float cardW = 378f * k;
        float headerH = hasHeader ? 26f * k : 0f;
        float headerGap = (hasHeader && st.showClock) ? 14f * k : 0f;

        float timeH = 0f, timeTopOff = 0f;
        if (st.showClock) {
            resetText(textPaint, safeFace(Ui.outfitLight, Ui.thin), 116f * k, 0xFFFFFFFF, -0.025f, true);
            textPaint.getTextBounds(tp.digits, 0, tp.digits.length(), boundsA);
            timeH = Math.max(1f, boundsA.height());
            timeTopOff = -boundsA.top;
            cardW = Math.max(cardW, boundsA.width() + 2 * padX + (!tp.ampm.isEmpty() ? 42f * k : 0f));
        }

        float dividerGap = (hasWx && (st.showClock || hasHeader)) ? 22f * k : 0f;
        float wxFooterH = hasWx ? (18f * k + 46f * k) : 0f;
        float cardH = padTop + headerH + headerGap + timeH + dividerGap + wxFooterH + padBot;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                BASE_MARGIN_X * k, BASE_MARGIN_TOP * k, BASE_MARGIN_BOTTOM * k,
                cardW, cardH, anchorOut);

        float left = anchorOut[0];
        float top = anchorOut[1];
        rectA.set(left, top, left + cardW, top + cardH);
        int atelierTint = computeAdaptiveGlassTint(0x0C1622, 0.38f, 0.74f, st.lightClock);
        drawGlassSurface(c, rectA, 30f * k, atelierTint, 0.78f, 14f * k, alpha, k, glassPainter);

        float curY = top + padTop;
        if (hasHeader) {
            float headerCy = curY + headerH * 0.5f;
            if (hasDate) {
                String dUpper = st.dateShort.toUpperCase(Locale.ROOT);
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 13.5f * k, withAlpha(0xCCFFFFFF, alpha), 0.16f, false);
                c.drawText(dUpper, left + padX, headerCy + Ui.halfCap(subPaint), subPaint);
            }
            if (hasWorld) {
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 12f * k, withAlpha(0xA4FFFFFF, alpha), 0.06f, false);
                float codeW = st.worldCode.isEmpty() ? 0f : subPaint.measureText(st.worldCode) + 6f * k;
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 12.5f * k, withAlpha(0xE8FFFFFF, alpha), 0.04f, true);
                float timeW = subPaint.measureText(st.worldTime);
                float pillW = codeW + timeW + 22f * k;
                float pillH = 26f * k;
                float pillR = left + cardW - padX;
                rectB.set(pillR - pillW, headerCy - pillH * 0.5f, pillR, headerCy + pillH * 0.5f);
                fillPaint.setShader(null);
                fillPaint.setColor(withAlpha(0x20FFFFFF, alpha));
                c.drawRoundRect(rectB, pillH * 0.5f, pillH * 0.5f, fillPaint);
                strokePaint.setStrokeWidth(Math.max(1f, 1f * k));
                strokePaint.setColor(withAlpha(0x2EFFFFFF, alpha));
                c.drawRoundRect(rectB, pillH * 0.5f, pillH * 0.5f, strokePaint);
                float px = rectB.left + 11f * k;
                if (!st.worldCode.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 12f * k, withAlpha(0xA4FFFFFF, alpha), 0.06f, false);
                    c.drawText(st.worldCode, px, headerCy + Ui.halfCap(subPaint), subPaint);
                    px += codeW;
                }
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 12.5f * k, withAlpha(0xE8FFFFFF, alpha), 0.04f, true);
                c.drawText(st.worldTime, px, headerCy + Ui.halfCap(subPaint), subPaint);
            }
            curY += headerH + headerGap;
        }

        if (st.showClock) {
            drawDimmedColonTime(c, tp, safeFace(Ui.outfitLight, Ui.lightClean), 116f * k, -0.025f,
                    left + padX, curY + timeTopOff, -1,
                    withAlpha(0xFCFFFFFF, alpha), withAlpha(0x9CFFFFFF, alpha), -4f * k, 0f, -1f, alpha, k);
            curY += timeH;
        }

        if (hasWx) {
            curY += dividerGap;
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(0x36FFFFFF, alpha));
            c.drawRect(left + padX, curY, left + cardW - padX, curY + Math.max(1f, 1f * k), fillPaint);
            curY += 18f * k;

            float wxCy = curY + 23f * k;
            float iconSize = 31f * k;
            float iconW = ctx != null ? Symbols.width(ctx, st.weatherIcon, iconSize) : iconSize;
            float x = left + padX;
            if (ctx != null) {
                Symbols.draw(ctx, c, st.weatherIcon, x + iconW * 0.5f, wxCy, iconSize, withAlpha(0xF2FFFFFF, alpha));
            }
            x += iconW + 13f * k;
            resetText(subPaint, safeFace(Ui.medium, Ui.regular), 30f * k, withAlpha(0xFAFFFFFF, alpha), -0.02f, true);
            c.drawText(st.tempText, x, curY + 24f * k, subPaint);
            if (!st.conditionText.isEmpty()) {
                resetText(subPaint, safeFace(Ui.regular, Ui.medium), 14.5f * k, withAlpha(0xC2FFFFFF, alpha), 0.01f, false);
                c.drawText(st.conditionText, x, curY + 44f * k, subPaint);
            }
            if (hasHL) {
                float rightEdge = left + cardW - padX;
                drawLabeledRightValue(c, "H ", st.highText, rightEdge, curY + 18f * k, 13.5f * k,
                        withAlpha(0xA6FFFFFF, alpha), withAlpha(0xF0FFFFFF, alpha));
                drawLabeledRightValue(c, "L ", st.lowText, rightEdge, curY + 39f * k, 13.5f * k,
                        withAlpha(0xA6FFFFFF, alpha), withAlpha(0xF0FFFFFF, alpha));
            }
        }
    }

    // -------------------------------------------------------------------------
    // 03. HORIZON PILL (frosted_pill) — Sleek 3-Chamber Floating Glass Island
    // -------------------------------------------------------------------------

    private void drawHorizonPill(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha,
            GlassSurfacePainter glassPainter) {
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && !st.dateShort.isEmpty();
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasMeta = hasDate || hasWorld;
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();

        float pillH = 86f * k;
        float padX = 32f * k;
        float chamberGap = 48f * k; // 24*k each side of divider

        float timeW = 0f;
        if (st.showClock) {
            resetText(textPaint, safeFace(Ui.outfitMedium, Ui.displayMedium), 50f * k, 0xFFFFFFFF, -0.025f, true);
            timeW = textPaint.measureText(tp.digits);
            if (!tp.ampm.isEmpty()) {
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 14f * k, 0xB8FFFFFF, 0.06f, false);
                timeW += 6f * k + subPaint.measureText(tp.ampm);
            }
        }

        String dateUpper = hasDate ? st.dateShort.toUpperCase(Locale.ROOT) : "";
        String worldLine = hasWorld ? ((st.worldCode.isEmpty() ? "" : st.worldCode + " \u00B7 ") + st.worldTime) : "";
        float metaW = 0f;
        if (hasDate) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 14f * k, 0xEBFFFFFF, 0.08f, false);
            metaW = Math.max(metaW, subPaint.measureText(dateUpper));
        }
        if (hasWorld) {
            resetText(subPaint, safeFace(Ui.regular, Ui.medium), 13.5f * k, 0xADFFFFFF, 0.04f, true);
            metaW = Math.max(metaW, subPaint.measureText(worldLine));
        }

        float wxW = 0f;
        float wxIconSize = 25f * k;
        float wxIconW = (hasWx && ctx != null) ? Symbols.width(ctx, st.weatherIcon, wxIconSize) : (hasWx ? wxIconSize : 0f);
        if (hasWx) {
            resetText(subPaint, safeFace(Ui.medium, Ui.regular), 27f * k, 0xFFFFFFFF, -0.02f, true);
            float tw = subPaint.measureText(st.tempText);
            float cw = 0f;
            if (!st.conditionText.isEmpty()) {
                resetText(subPaint, safeFace(Ui.regular, Ui.medium), 13f * k, 0xB0FFFFFF, 0f, false);
                cw = subPaint.measureText(st.conditionText);
            }
            wxW = wxIconW + 11f * k + Math.max(tw, cw);
        }

        int chambers = (st.showClock ? 1 : 0) + (hasMeta ? 1 : 0) + (hasWx ? 1 : 0);
        if (chambers == 0) return;
        float pillW = 2 * padX + timeW + metaW + wxW + Math.max(0, chambers - 1) * chamberGap;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                BASE_MARGIN_X * k, BASE_MARGIN_TOP * k, 54f * k,
                pillW, pillH, anchorOut);

        float left = anchorOut[0];
        float top = anchorOut[1];
        float cy = top + pillH * 0.5f;
        rectA.set(left, top, left + pillW, top + pillH);
        int pillTint = computeAdaptiveGlassTint(0x0E1822, 0.40f, 0.74f, st.lightClock);
        drawGlassSurface(c, rectA, pillH * 0.5f, pillTint, 0.76f, 12f * k, alpha, k, glassPainter);

        float cx = left + padX;
        boolean needDiv = false;
        if (st.showClock) {
            resetText(textPaint, safeFace(Ui.outfitMedium, Ui.displayMedium), 50f * k, 0xFFFFFFFF, -0.025f, true);
            float base = cy + Ui.halfCap(textPaint);
            drawDimmedColonTime(c, tp, safeFace(Ui.outfitMedium, Ui.displayMedium), 50f * k, -0.025f,
                    cx, base, -1, withAlpha(0xFCFFFFFF, alpha), withAlpha(0x9CFFFFFF, alpha), -2.5f * k, 0f, -1f, alpha, k);
            cx += timeW;
            needDiv = true;
        }
        if (hasMeta) {
            if (needDiv) {
                cx = drawVerticalHairline(c, cx, cy, 38f * k, chamberGap, withAlpha(0x36FFFFFF, alpha), k);
            }
            if (hasDate && hasWorld) {
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 14f * k, withAlpha(0xEBFFFFFF, alpha), 0.08f, false);
                c.drawText(dateUpper, cx, cy - 4f * k, subPaint);
                resetText(subPaint, safeFace(Ui.regular, Ui.medium), 13.5f * k, withAlpha(0xADFFFFFF, alpha), 0.04f, true);
                c.drawText(worldLine, cx, cy + 16f * k, subPaint);
            } else if (hasDate) {
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 14.5f * k, withAlpha(0xEBFFFFFF, alpha), 0.08f, false);
                c.drawText(dateUpper, cx, cy + Ui.halfCap(subPaint), subPaint);
            } else {
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 14.5f * k, withAlpha(0xD8FFFFFF, alpha), 0.04f, true);
                c.drawText(worldLine, cx, cy + Ui.halfCap(subPaint), subPaint);
            }
            cx += metaW;
            needDiv = true;
        }
        if (hasWx) {
            if (needDiv) {
                cx = drawVerticalHairline(c, cx, cy, 38f * k, chamberGap, withAlpha(0x36FFFFFF, alpha), k);
            }
            if (ctx != null) {
                Symbols.draw(ctx, c, st.weatherIcon, cx + wxIconW * 0.5f, cy, wxIconSize, withAlpha(0xEEFFFFFF, alpha));
            }
            cx += wxIconW + 11f * k;
            if (!st.conditionText.isEmpty()) {
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 26f * k, withAlpha(0xFAFFFFFF, alpha), -0.02f, true);
                c.drawText(st.tempText, cx, cy + 2f * k, subPaint);
                resetText(subPaint, safeFace(Ui.regular, Ui.medium), 13f * k, withAlpha(0xB4FFFFFF, alpha), 0f, false);
                c.drawText(st.conditionText, cx, cy + 19f * k, subPaint);
            } else {
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 28f * k, withAlpha(0xFAFFFFFF, alpha), -0.02f, true);
                c.drawText(st.tempText, cx, cy + Ui.halfCap(subPaint), subPaint);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 04. MONOGRAPH SERIF (modern_serif) — Fine-Art Museum & Architectural Digest
    // -------------------------------------------------------------------------

    private void drawMonographSerif(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha) {
        int align = alignForPosition(pos);
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && !st.dateLong.isEmpty();
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasFoot = hasWx || hasWorld;

        // Upgraded Cormorant Garamond Medium/SemiBold + calibrated optical micro-lift for effortless 4K TV readability
        Typeface heroSerif = safeFace(Ui.serifMedium, safeFace(Ui.serifLight, Typeface.SERIF));
        Typeface boldSerif = safeFace(Ui.serifSemiBold, heroSerif);

        String eyebrow = hasDate ? st.dateLong.replace(",", " \u00B7").toUpperCase(Locale.ROOT) : "";
        float eyebrowW = 0f, eyebrowH = hasDate ? 20f * k : 0f;
        if (hasDate) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 15.5f * k, withAlpha(IVORY_SECONDARY, alpha), 0.22f, false);
            eyebrowW = subPaint.measureText(eyebrow) + 50f * k;
        }

        float timeW = 0f, timeH = 0f, timeTopOff = 0f;
        if (st.showClock) {
            resetText(textPaint, heroSerif, 192f * k, withAlpha(IVORY_PRIMARY, alpha), -0.02f, true);
            textPaint.getTextBounds(tp.digits, 0, tp.digits.length(), boundsA);
            timeW = Math.max(1f, boundsA.width()) + (!tp.ampm.isEmpty() ? 42f * k : 0f);
            timeH = Math.max(1f, boundsA.height());
            timeTopOff = -boundsA.top;
        }

        float wxIconSize = 22f * k;
        float wxIconW = (hasWx && ctx != null) ? Symbols.width(ctx, st.weatherIcon, wxIconSize) : (hasWx ? wxIconSize : 0f);
        float wxW = 0f;
        if (hasWx) {
            resetText(subPaint, boldSerif, 29f * k, withAlpha(IVORY_PRIMARY, alpha), 0f, true);
            wxW = wxIconW + 10f * k + subPaint.measureText(st.tempText);
            if (!st.conditionText.isEmpty()) {
                resetText(subPaint, safeFace(Ui.serifItalic, Typeface.SERIF), 25f * k, withAlpha(IVORY_SECONDARY, alpha), 0.01f, false);
                wxW += 10f * k + subPaint.measureText(st.conditionText);
            }
        }
        String worldStr = hasWorld ? ((st.worldCode.isEmpty() ? "" : st.worldCode + " ") + st.worldTime) : "";
        float worldW = 0f;
        if (hasWorld) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 15f * k, withAlpha(IVORY_MUTED, alpha), 0.14f, true);
            worldW = subPaint.measureText(worldStr);
        }
        float footContentW = wxW + ((hasWx && hasWorld) ? 28f * k : 0f) + worldW;

        float blockW = Math.max(Math.max(eyebrowW, timeW), footContentW);
        float eyebrowGap = (hasDate && st.showClock) ? 14f * k : 0f;
        float ruleGap = (hasFoot && (st.showClock || hasDate)) ? 18f * k : 0f;
        float footH = hasFoot ? 38f * k : 0f;
        float blockH = eyebrowH + eyebrowGap + timeH + ruleGap + footH;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                84f * k, 64f * k, 62f * k,
                blockW, blockH, anchorOut);

        float left = anchorOut[0];
        float curY = anchorOut[1];
        float ruleThickness = Math.max(1.5f, 1.5f * k);
        if (hasDate) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 15.5f * k, withAlpha(IVORY_SECONDARY, alpha), 0.22f, false);
            applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
            float txtW = subPaint.measureText(eyebrow);
            float rowW = txtW + 50f * k;
            float rx = alignedX(left, blockW, rowW, align);
            float cy = curY + 10f * k;
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(IVORY_RULE, alpha));
            if (align < 0) {
                c.drawText(eyebrow, rx, cy + Ui.halfCap(subPaint), subPaint);
                c.drawRect(rx + txtW + 14f * k, cy, rx + rowW, cy + ruleThickness, fillPaint);
            } else {
                c.drawRect(rx, cy, rx + 36f * k, cy + ruleThickness, fillPaint);
                c.drawText(eyebrow, rx + 50f * k, cy + Ui.halfCap(subPaint), subPaint);
            }
            subPaint.clearShadowLayer();
            curY += eyebrowH + eyebrowGap;
        }

        if (st.showClock) {
            float anchorX = align < 0 ? left : (align == 0 ? left + blockW * 0.5f : left + blockW);
            drawDimmedColonTime(c, tp, heroSerif, 192f * k, -0.02f,
                    anchorX, curY + timeTopOff, align,
                    withAlpha(IVORY_PRIMARY, alpha), withAlpha(0xC2FBF7EE, alpha), -12f * k, 0f,
                    st.lightClock, alpha, k);
            curY += timeH;
        }

        if (hasFoot) {
            curY += ruleGap;
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(IVORY_RULE, alpha));
            c.drawRect(left, curY, left + blockW, curY + ruleThickness, fillPaint);
            float fCy = curY + 26f * k;
            if (hasWx) {
                float wxX = (hasWorld || align < 0) ? left : alignedX(left, blockW, wxW, align);
                if (ctx != null) {
                    Symbols.draw(ctx, c, st.weatherIcon, wxX + wxIconW * 0.5f, fCy, wxIconSize, withAlpha(IVORY_PRIMARY, alpha));
                }
                wxX += wxIconW + 10f * k;
                resetText(subPaint, boldSerif, 29f * k, withAlpha(IVORY_PRIMARY, alpha), 0f, true);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                c.drawText(st.tempText, wxX, fCy + Ui.halfCap(subPaint), subPaint);
                wxX += subPaint.measureText(st.tempText);
                if (!st.conditionText.isEmpty()) {
                    wxX += 10f * k;
                    resetText(subPaint, safeFace(Ui.serifItalic, Typeface.SERIF), 25f * k, withAlpha(IVORY_SECONDARY, alpha), 0.01f, false);
                    applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                    c.drawText(st.conditionText, wxX, fCy + Ui.halfCap(subPaint), subPaint);
                }
                subPaint.clearShadowLayer();
            }
            if (hasWorld) {
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 15f * k, withAlpha(IVORY_MUTED, alpha), 0.14f, true);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                float worldX = hasWx ? (left + blockW - worldW) : alignedX(left, blockW, worldW, align);
                c.drawText(worldStr, worldX, fCy + Ui.halfCap(subPaint), subPaint);
                subPaint.clearShadowLayer();
            }
        }
    }

    // -------------------------------------------------------------------------
    // 05. KINETIC STACK (stacked) — Swiss Poster Stacked Condensed + Metadata Rail
    // -------------------------------------------------------------------------

    private void drawKineticStack(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha) {
        int align = alignForPosition(pos);
        boolean mirrorLeft = align < 0; // On Left anchors, giant digits sit flush-left and rail hugs their right
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && (!st.weekdayShort.isEmpty() || !st.dayMonthShort.isEmpty());
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasRail = hasDate || hasWx || hasWorld;

        float digitSize = 170f * k;
        float digitsW = 0f, hhH = 0f, mmH = 0f, stackGap = 14f * k, digitsH = 0f;
        float hhTopOff = 0f, mmTopOff = 0f;
        if (st.showClock) {
            resetText(textPaint, safeFace(Ui.condensedBold, Ui.displaySemibold), digitSize, 0xFFFFFFFF, -0.015f, true);
            textPaint.getTextBounds(tp.hour, 0, tp.hour.length(), boundsA);
            textPaint.getTextBounds(tp.minute, 0, tp.minute.length(), boundsB);
            digitsW = Math.max(boundsA.width(), boundsB.width());
            hhH = Math.max(1f, boundsA.height());
            mmH = Math.max(1f, boundsB.height());
            hhTopOff = -boundsA.top;
            mmTopOff = -boundsB.top;
            digitsH = hhH + stackGap + mmH;
        }

        float railW = 0f;
        float wxIconSize = 21f * k;
        float wxIconW = (hasWx && ctx != null) ? Symbols.width(ctx, st.weatherIcon, wxIconSize) : (hasWx ? wxIconSize : 0f);
        if (hasDate) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 20f * k, 0xFFFFFFFF, 0.14f, false);
            railW = Math.max(railW, subPaint.measureText(st.weekdayShort));
            resetText(subPaint, safeFace(Ui.medium, Ui.regular), 13.5f * k, 0xBFFFFFFF, 0.14f, false);
            railW = Math.max(railW, subPaint.measureText(st.dayMonthShort));
        }
        if (hasWx) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 28f * k, 0xFFFFFFFF, -0.02f, true);
            railW = Math.max(railW, wxIconW + 7f * k + subPaint.measureText(st.tempText));
            if (!st.conditionText.isEmpty()) {
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 11.5f * k, 0xBDFFFFFF, 0.18f, false);
                railW = Math.max(railW, subPaint.measureText(st.conditionText.toUpperCase(Locale.ROOT)));
            }
        }
        String worldStr = hasWorld ? ((st.worldCode.isEmpty() ? "" : st.worldCode + " ") + st.worldTime) : "";
        if (hasWorld) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 13.5f * k, 0xCCFFFFFF, 0.14f, true);
            railW = Math.max(railW, subPaint.measureText(worldStr));
        }

        float barW = (st.showClock && hasRail) ? 3f * k : 0f;
        float railGap = (st.showClock && hasRail) ? 18f * k : 0f;
        float blockW = digitsW + (hasRail ? (railW + barW + 2 * railGap) : 0f);
        float blockH = Math.max(digitsH, hasRail ? 180f * k : 0f);

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                74f * k, 64f * k, 58f * k,
                blockW, blockH, anchorOut);

        float left = anchorOut[0];
        float top = anchorOut[1];
        float digitsColLeft = mirrorLeft ? left : (left + blockW - digitsW);
        float barX = mirrorLeft ? (digitsColLeft + digitsW + railGap) : (digitsColLeft - railGap - barW);
        float railAnchorX = mirrorLeft ? (barX + barW + railGap) : (barX - railGap);

        if (st.showClock) {
            resetText(textPaint, safeFace(Ui.condensedBold, Ui.displaySemibold), digitSize, withAlpha(0xFCFFFFFF, alpha), -0.015f, true);
            applyOpticalLift(textPaint, st.lightClock, true, alpha, k);
            textPaint.getTextBounds(tp.hour, 0, tp.hour.length(), boundsA);
            float hx = mirrorLeft ? (digitsColLeft - boundsA.left) : (digitsColLeft + digitsW - boundsA.right);
            c.drawText(tp.hour, hx, top + hhTopOff, textPaint);

            textPaint.setColor(withAlpha(0xCCFFFFFF, alpha));
            textPaint.getTextBounds(tp.minute, 0, tp.minute.length(), boundsB);
            float mx = mirrorLeft ? (digitsColLeft - boundsB.left) : (digitsColLeft + digitsW - boundsB.right);
            c.drawText(tp.minute, mx, top + hhH + stackGap + mmTopOff, textPaint);
            textPaint.clearShadowLayer();
        }

        if (st.showClock && hasRail) {
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(0xECFFFFFF, alpha));
            rectA.set(barX, top + 4f * k, barX + barW, top + blockH - 4f * k);
            c.drawRoundRect(rectA, barW * 0.5f, barW * 0.5f, fillPaint);
        }

        if (hasRail) {
            float topY = top + 6f * k;
            float midY = top + blockH * 0.50f;
            float botY = top + blockH - 6f * k;

            if (hasDate) {
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 21f * k, withAlpha(0xFCFFFFFF, alpha), 0.14f, false);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                float dw = subPaint.measureText(st.weekdayShort);
                float dx = mirrorLeft ? railAnchorX : (railAnchorX - dw);
                c.drawText(st.weekdayShort, dx, topY + 18f * k, subPaint);

                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 14.5f * k, withAlpha(0xE4FFFFFF, alpha), 0.14f, false);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                float dmw = subPaint.measureText(st.dayMonthShort);
                float dmx = mirrorLeft ? railAnchorX : (railAnchorX - dmw);
                c.drawText(st.dayMonthShort, dmx, topY + 38f * k, subPaint);
                subPaint.clearShadowLayer();
            }

            if (hasWx) {
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 29f * k, withAlpha(0xFCFFFFFF, alpha), -0.02f, true);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                float tw = subPaint.measureText(st.tempText);
                float rowW = wxIconW + 7f * k + tw;
                float rx = mirrorLeft ? railAnchorX : (railAnchorX - rowW);
                float wy = hasDate && hasWorld ? midY : (hasDate ? botY - 20f * k : topY + 22f * k);
                if (ctx != null) {
                    Symbols.draw(ctx, c, st.weatherIcon, rx + wxIconW * 0.5f, wy - 4f * k, wxIconSize, withAlpha(0xFAFFFFFF, alpha));
                }
                c.drawText(st.tempText, rx + wxIconW + 7f * k, wy + 5f * k, subPaint);
                if (!st.conditionText.isEmpty()) {
                    String condU = st.conditionText.toUpperCase(Locale.ROOT);
                    resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 12.5f * k, withAlpha(0xE0FFFFFF, alpha), 0.16f, false);
                    applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                    float cw = subPaint.measureText(condU);
                    float cx = mirrorLeft ? railAnchorX : (railAnchorX - cw);
                    c.drawText(condU, cx, wy + 23f * k, subPaint);
                }
                subPaint.clearShadowLayer();
            }

            if (hasWorld) {
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 14.5f * k, withAlpha(0xECFFFFFF, alpha), 0.14f, true);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                float ww = subPaint.measureText(worldStr);
                float wx = mirrorLeft ? railAnchorX : (railAnchorX - ww);
                c.drawText(worldStr, wx, botY, subPaint);
                subPaint.clearShadowLayer();
            }
        }
    }

    // -------------------------------------------------------------------------
    // 06. ATELIER OUTLINE (outline) — Clean Outer-Masked Hollow Geometric Type
    // -------------------------------------------------------------------------

    private void drawAtelierOutline(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha) {
        int align = alignForPosition(pos);
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && (!st.weekdayShort.isEmpty() || !st.dayMonthShort.isEmpty());
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasStrip = hasDate || hasWx || hasWorld;

        float fontSize = 172f * k;
        float clockW = 0f, clockH = 0f, clockTopOff = 0f;
        if (st.showClock) {
            resetText(textPaint, safeFace(Ui.outfitBold, Ui.displaySemibold), fontSize, 0xFFFFFFFF, -0.03f, true);
            textPaint.getTextBounds(tp.digits, 0, tp.digits.length(), boundsA);
            clockW = Math.max(1f, boundsA.width()) + 8f * k;
            clockH = Math.max(1f, boundsA.height());
            clockTopOff = -boundsA.top;
        }

        String dateTag = (st.weekdayShort + " " + st.dayMonthShort).trim();
        float tagW = 0f;
        if (hasDate) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 12.5f * k, 0xFF0B121C, 0.14f, false);
            tagW = subPaint.measureText(dateTag) + 24f * k;
        }
        String wxStr = hasWx ? (st.tempText + (st.conditionText.isEmpty() ? "" : (" " + st.conditionText))) : "";
        float wxIconSize = 19f * k;
        float wxIconW = (hasWx && ctx != null) ? Symbols.width(ctx, st.weatherIcon, wxIconSize) : (hasWx ? wxIconSize : 0f);
        float wxW = 0f;
        if (hasWx) {
            resetText(subPaint, safeFace(Ui.medium, Ui.regular), 16f * k, 0xF2FFFFFF, 0.04f, true);
            wxW = wxIconW + 7f * k + subPaint.measureText(wxStr);
        }
        String worldStr = hasWorld ? ((st.worldCode.isEmpty() ? "" : st.worldCode + " ") + st.worldTime) : "";
        float worldW = 0f;
        if (hasWorld) {
            resetText(subPaint, safeFace(Ui.medium, Ui.regular), 14.5f * k, 0xD2FFFFFF, 0.12f, true);
            worldW = subPaint.measureText(worldStr);
        }
        float stripW = tagW + (hasDate && (hasWx || hasWorld) ? 16f * k : 0f)
                + wxW + (hasWx && hasWorld ? 28f * k : 0f) + worldW;

        float stripGap = (st.showClock && hasStrip) ? 16f * k : 0f;
        float stripH = hasStrip ? 28f * k : 0f;
        float blockW = Math.max(clockW, stripW);
        float blockH = clockH + stripGap + stripH;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                78f * k, 56f * k, 58f * k,
                blockW, blockH, anchorOut);

        float left = anchorOut[0];
        float curY = anchorOut[1];

        if (st.showClock) {
            resetText(textPaint, safeFace(Ui.outfitBold, Ui.displaySemibold), fontSize, 0xFFFFFFFF, -0.03f, true);
            textPaint.getTextBounds(tp.digits, 0, tp.digits.length(), boundsA);
            float drawX = alignedX(left, blockW, clockW, align) - boundsA.left + 4f * k;
            float baseY = curY + clockTopOff;
            int smokedFill = computeAdaptiveGlassTint(0x0A1018, 0.14f, 0.42f, st.lightClock);
            int counterRim = computeAdaptiveGlassTint(0x080C12, 0.34f, 0.74f, st.lightClock);
            drawCleanOuterContour(c, tp.digits, safeFace(Ui.outfitBold, Ui.displaySemibold),
                    fontSize, -0.03f, drawX, baseY, 3.2f * k,
                    withAlpha(0xFCFFFFFF, alpha), withAlpha(smokedFill, alpha), withAlpha(counterRim, alpha), k);
            curY += clockH + stripGap;
        }

        if (hasStrip) {
            float sx = alignedX(left, blockW, stripW, align);
            float scy = curY + stripH * 0.5f;
            if (hasDate) {
                rectB.set(sx, curY + 1f * k, sx + tagW, curY + stripH - 1f * k);
                fillPaint.setShader(null);
                fillPaint.setColor(withAlpha(0xF6FFFFFF, alpha));
                c.drawRoundRect(rectB, 6f * k, 6f * k, fillPaint);
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 12.5f * k, withAlpha(0xFF0B121C, alpha), 0.14f, false);
                c.drawText(dateTag, sx + 12f * k, scy + Ui.halfCap(subPaint), subPaint);
                sx += tagW + (hasWx || hasWorld ? 16f * k : 0f);
            }
            if (hasWx) {
                if (ctx != null) {
                    Symbols.draw(ctx, c, st.weatherIcon, sx + wxIconW * 0.5f, scy, wxIconSize, withAlpha(0xFAFFFFFF, alpha));
                }
                sx += wxIconW + 7f * k;
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 16.5f * k, withAlpha(0xFAFFFFFF, alpha), 0.04f, true);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                c.drawText(wxStr, sx, scy + Ui.halfCap(subPaint), subPaint);
                sx += subPaint.measureText(wxStr);
                subPaint.clearShadowLayer();
                if (hasWorld) {
                    fillPaint.setShader(null);
                    fillPaint.setColor(withAlpha(0xA4FFFFFF, alpha));
                    c.drawCircle(sx + 14f * k, scy, Math.max(1.5f, 2f * k), fillPaint);
                    sx += 28f * k;
                }
            }
            if (hasWorld) {
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 15f * k, withAlpha(0xECFFFFFF, alpha), 0.12f, true);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                c.drawText(worldStr, sx, scy + Ui.halfCap(subPaint), subPaint);
                subPaint.clearShadowLayer();
            }
        }
    }

    /**
     * Draws razor-clean outer architectural contours with ZERO internal variable-font overlap seams by caching
     * a once-per-minute {@code DST_OUT} punched glyph bitmap (including optional dark outer counter-rim so
     * hollow contours remain crisp even over pure white skies or snowfields).
     */
    private void drawCleanOuterContour(
            Canvas c, String text, Typeface tf, float fontSize, float letterSpacing,
            float drawX, float baselineY, float strokeWidthPx, int strokeColor, int fillColor, int counterRimColor, float k) {
        String key = text + "|" + Math.round(fontSize * 10f) + "|" + Math.round(strokeWidthPx * 10f)
                + "|" + strokeColor + "|" + fillColor + "|" + counterRimColor + "|" + (tf != null ? tf.hashCode() : 0);
        if (!key.equals(cachedOutlineKey) || cachedOutlineBitmap == null || cachedOutlineBitmap.isRecycled()) {
            resetText(textPaint, tf, fontSize, 0xFFFFFFFF, letterSpacing, true);
            textPaint.getTextBounds(text, 0, text.length(), boundsB);
            int pad = Math.max(8, Math.round(strokeWidthPx * 4.5f + 6f * k));
            int bw = Math.max(1, boundsB.width() + 2 * pad);
            int bh = Math.max(1, boundsB.height() + 2 * pad);
            if (cachedOutlineBitmap != null && !cachedOutlineBitmap.isRecycled()) {
                cachedOutlineBitmap.recycle();
            }
            Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas bc = new Canvas(bmp);
            float tx = pad - boundsB.left;
            float ty = pad - boundsB.top;

            // 1. Optional dark outer counter-halo rim behind bright outer stroke so outlines read over white snow/sky
            if ((counterRimColor >>> 24) > 0) {
                textPaint.setStyle(Paint.Style.STROKE);
                textPaint.setStrokeJoin(Paint.Join.ROUND);
                textPaint.setStrokeWidth(Math.max(4f, strokeWidthPx * 3.4f));
                textPaint.setColor(counterRimColor);
                bc.drawText(text, tx, ty, textPaint);
            }

            // 2. Crisp white outer stroke at 2x target width, then punch interior with DST_OUT -> zero overlap seams!
            textPaint.setStyle(Paint.Style.STROKE);
            textPaint.setStrokeJoin(Paint.Join.ROUND);
            textPaint.setStrokeWidth(Math.max(2f, strokeWidthPx * 2f));
            textPaint.setColor(strokeColor);
            bc.drawText(text, tx, ty, textPaint);

            outlineDstOutPaint.setTypeface(tf);
            outlineDstOutPaint.setTextSize(fontSize);
            outlineDstOutPaint.setLetterSpacing(letterSpacing);
            outlineDstOutPaint.setFontFeatureSettings("'tnum', 'lnum'");
            outlineDstOutPaint.setStyle(Paint.Style.FILL);
            outlineDstOutPaint.setColor(0xFF000000);
            bc.drawText(text, tx, ty, outlineDstOutPaint);

            // 3. Optional subtle translucent smoked glass interior veil inside the punched contour
            if ((fillColor >>> 24) > 0) {
                textPaint.setStyle(Paint.Style.FILL);
                textPaint.setColor(fillColor);
                bc.drawText(text, tx, ty, textPaint);
            }
            cachedOutlineBitmap = bmp;
            cachedOutlineKey = key;
            cachedOutlineOffsetX = -tx;
            cachedOutlineOffsetY = -ty;
        }
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);
        c.drawBitmap(cachedOutlineBitmap, drawX + cachedOutlineOffsetX, baselineY + cachedOutlineOffsetY, fillPaint);
    }

    // -------------------------------------------------------------------------
    // 07. SOLARI SPLIT-FLAP (split_flap) — Mid-Century Mechanical Horology
    // -------------------------------------------------------------------------

    private void drawSolariSplitFlap(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha) {
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && (!st.weekdayShort.isEmpty() || !st.dayMonthShort.isEmpty());
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasStrip = hasDate || hasWx || hasWorld;

        float unitW = 336f * k;
        float tileGap = 12f * k;
        float tileW = (unitW - tileGap) * 0.5f;
        float tileH = st.showClock ? 158f * k : 0f;
        float stripGap = (st.showClock && hasStrip) ? 10f * k : 0f;
        float stripH = hasStrip ? 46f * k : 0f;
        float blockH = tileH + stripGap + stripH;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                74f * k, 64f * k, 58f * k,
                unitW, blockH, anchorOut);

        float left = anchorOut[0];
        float curY = anchorOut[1];

        if (st.showClock) {
            float tileR = 20f * k;
            float top = curY;
            float bot = top + tileH;
            float cy = (top + bot) * 0.5f;
            if (cachedSolariTileGrad == null || cachedSolariTileTop != top || cachedSolariTileBot != bot) {
                cachedSolariTileTop = top;
                cachedSolariTileBot = bot;
                cachedSolariTileGrad = new LinearGradient(left, top, left, bot,
                        new int[] {0xF21F222A, 0xF216191F, 0xF50D0F14, 0xF511141A, 0xF2181B22},
                        new float[] {0f, 0.49f, 0.50f, 0.52f, 1f}, Shader.TileMode.CLAMP);
            }
            resetText(textPaint, safeFace(Ui.oswaldMedium, Ui.condensedBold), 108f * k, withAlpha(SOLARI_CREAM, alpha), 0.02f, true);

            for (int idx = 0; idx < 2; idx++) {
                float tl = left + idx * (tileW + tileGap);
                float tr = tl + tileW;
                rectA.set(tl, top, tr, bot);
                fillPaint.setShader(cachedSolariTileGrad);
                fillPaint.setAlpha(Math.round(255f * alpha));
                c.drawRoundRect(rectA, tileR, tileR, fillPaint);
                fillPaint.setShader(null);
                fillPaint.setAlpha(255);

                strokePaint.setStrokeWidth(Math.max(1f, 1.15f * k));
                strokePaint.setColor(withAlpha(0x2EFFFFFF, alpha));
                c.drawRoundRect(rectA, tileR, tileR, strokePaint);

                String part = idx == 0 ? tp.hour : tp.minute;
                textPaint.getTextBounds(part, 0, part.length(), boundsA);
                float tx = tl + (tileW - boundsA.width()) * 0.5f - boundsA.left;
                float ty = top + (tileH - boundsA.height()) * 0.5f - boundsA.top - 2f * k;
                c.drawText(part, tx, ty, textPaint);

                // Recessed mechanical center split channel + specular bottom lip
                fillPaint.setColor(withAlpha(0xFA06070A, alpha));
                c.drawRect(tl + 1f * k, cy - 1.5f * k, tr - 1f * k, cy + 1.5f * k, fillPaint);
                fillPaint.setColor(withAlpha(0x18FFFFFF, alpha));
                c.drawRect(tl + 2f * k, cy + 1.5f * k, tr - 2f * k, cy + 2.5f * k, fillPaint);

                // Machined side hinge pins
                float pinW = 5f * k, pinH = 18f * k;
                fillPaint.setColor(withAlpha(0xFA08090C, alpha));
                rectB.set(tl + 6f * k, cy - pinH * 0.5f, tl + 6f * k + pinW, cy + pinH * 0.5f);
                c.drawRoundRect(rectB, 2f * k, 2f * k, fillPaint);
                strokePaint.setColor(withAlpha(0x24FFFFFF, alpha));
                c.drawRoundRect(rectB, 2f * k, 2f * k, strokePaint);
                rectB.set(tr - 6f * k - pinW, cy - pinH * 0.5f, tr - 6f * k, cy + pinH * 0.5f);
                c.drawRoundRect(rectB, 2f * k, 2f * k, fillPaint);
                c.drawRoundRect(rectB, 2f * k, 2f * k, strokePaint);

                if (idx == 0) {
                    String tag = tp.ampm.isEmpty() ? "24H" : tp.ampm;
                    resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 10f * k, withAlpha(0x60F5F1E6, alpha), 0.14f, false);
                    c.drawText(tag, tl + 14f * k, bot - 11f * k, subPaint);
                }
            }
            curY += tileH + stripGap;
        }

        if (hasStrip) {
            float stop = curY;
            float sbot = stop + stripH;
            float scy = (stop + sbot) * 0.5f;
            if (cachedSolariStripGrad == null || cachedSolariStripTop != stop || cachedSolariStripBot != sbot) {
                cachedSolariStripTop = stop;
                cachedSolariStripBot = sbot;
                cachedSolariStripGrad = new LinearGradient(left, stop, left, sbot,
                        new int[] {0xEE171A21, 0xF2111319}, null, Shader.TileMode.CLAMP);
            }
            rectA.set(left, stop, left + unitW, sbot);
            fillPaint.setShader(cachedSolariStripGrad);
            fillPaint.setAlpha(Math.round(255f * alpha));
            c.drawRoundRect(rectA, 13f * k, 13f * k, fillPaint);
            fillPaint.setShader(null);
            fillPaint.setAlpha(255);
            strokePaint.setStrokeWidth(Math.max(1f, 1.1f * k));
            strokePaint.setColor(withAlpha(0x28FFFFFF, alpha));
            c.drawRoundRect(rectA, 13f * k, 13f * k, strokePaint);

            if (hasDate) {
                String dStr = (st.weekdayShort + " " + st.dayMonthShort).trim();
                resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 12f * k, withAlpha(0xCCF5F1E6, alpha), 0.10f, false);
                c.drawText(dStr, left + 16f * k, scy + Ui.halfCap(subPaint), subPaint);
            }

            float rx = left + unitW - 16f * k;
            if (hasWorld) {
                String wStr = (st.worldCode.isEmpty() ? "" : st.worldCode + " ") + st.worldTime;
                resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 12f * k, withAlpha(0xA4F5F1E6, alpha), 0.06f, true);
                float ww = subPaint.measureText(wStr);
                c.drawText(wStr, rx - ww, scy + Ui.halfCap(subPaint), subPaint);
                rx -= ww;
                if (hasWx) {
                    rx -= 12f * k;
                    fillPaint.setColor(withAlpha(0x32F5F1E6, alpha));
                    c.drawRect(rx, scy - 7f * k, rx + Math.max(1f, 1f * k), scy + 7f * k, fillPaint);
                    rx -= 12f * k;
                }
            }
            if (hasWx) {
                resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 14f * k, withAlpha(SOLARI_CREAM, alpha), 0.02f, true);
                float tw = subPaint.measureText(st.tempText);
                c.drawText(st.tempText, rx - tw, scy + Ui.halfCap(subPaint), subPaint);
                rx -= tw + 6f * k;
                float iconSize = 17f * k;
                float iconW = ctx != null ? Symbols.width(ctx, st.weatherIcon, iconSize) : iconSize;
                if (ctx != null) {
                    Symbols.draw(ctx, c, st.weatherIcon, rx - iconW * 0.5f, scy, iconSize, withAlpha(SOLARI_AMBER, alpha));
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 08. CHRONO SWISS (digital_mono) — Dieter Rams / Leica Precision Grid
    // -------------------------------------------------------------------------

    private void drawChronoSwiss(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha) {
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && (!st.weekdayShort.isEmpty() || !st.dayMonthShort.isEmpty());
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasGrid = hasWx || hasWorld;

        float padX = 22f * k;
        float padY = 18f * k;
        float innerW = 368f * k;
        float panelW = innerW + 2 * padX;
        float headH = (hasDate || st.showClock) ? 26f * k : 0f;
        float timeH = st.showClock ? 124f * k : 0f;
        float gridH = hasGrid ? 58f * k : 0f;
        float blockH = 2 * padY + headH + timeH + gridH;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                62f * k, 52f * k, 50f * k,
                panelW, blockH, anchorOut);

        float boxLeft = anchorOut[0];
        float boxTop = anchorOut[1];
        float left = boxLeft + padX;
        float right = left + innerW;
        float curY = boxTop + padY;

        // Adaptive frosted technical veil: stays 0% invisible on dark scenes, glides smoothly in over bright/busy scenes
        float veilT = smoothstep(0.32f, 0.90f, st.lightClock);
        if (veilT > 0.02f) {
            rectA.set(boxLeft, boxTop, boxLeft + panelW, boxTop + blockH);
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(blackAlpha(0.58f * veilT), alpha));
            c.drawRoundRect(rectA, 18f * k, 18f * k, fillPaint);
            strokePaint.setStrokeWidth(Math.max(1f, 1.1f * k));
            strokePaint.setColor(withAlpha(withAlpha(0x30FFFFFF, veilT), alpha));
            c.drawRoundRect(rectA, 18f * k, 18f * k, strokePaint);
        }

        Typeface monoHero = safeFace(Ui.monoRegular, safeFace(Ui.monoLight, Typeface.MONOSPACE));
        Typeface monoLabel = safeFace(Ui.monoMedium, Typeface.MONOSPACE);

        // Top technical header bar with Braun vermilion signal dot
        if (headH > 0f) {
            float hy = curY + 9f * k;
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(BRAUN_VERMILION, alpha));
            c.drawCircle(left + 3.5f * k, hy, Math.max(2f, 3.8f * k), fillPaint);

            resetText(subPaint, monoLabel, 12f * k, withAlpha(0xDEFFFFFF, alpha), 0.18f, false);
            applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
            c.drawText("LOCAL", left + 16f * k, hy + Ui.halfCap(subPaint), subPaint);

            if (hasDate) {
                String dStr = (st.weekdayShort + " \u00B7 " + st.dayMonthShort).trim();
                resetText(subPaint, monoLabel, 13f * k, withAlpha(0xF5FFFFFF, alpha), 0.14f, false);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                float dw = subPaint.measureText(dStr);
                c.drawText(dStr, right - dw, hy + Ui.halfCap(subPaint), subPaint);
            }
            subPaint.clearShadowLayer();
            fillPaint.setColor(withAlpha(0x5AFFFFFF, alpha));
            c.drawRect(left, curY + headH - 1f * k, right, curY + headH, fillPaint);
            curY += headH;
        }

        if (st.showClock) {
            int align = alignForPosition(pos);
            float anchorX = align < 0 ? left : (align == 0 ? (left + right) * 0.5f : right);
            resetText(textPaint, monoHero, 120f * k, 0xFFFFFFFF, -0.055f, true);
            textPaint.getTextBounds(tp.digits, 0, tp.digits.length(), boundsA);
            float baseline = curY + (timeH - boundsA.height()) * 0.5f - boundsA.top;
            drawDimmedColonTime(c, tp, monoHero, 120f * k, -0.055f,
                    anchorX, baseline, align,
                    withAlpha(0xFFFFFFFF, alpha), withAlpha(BRAUN_VERMILION, alpha), -6f * k, -14f * k,
                    st.lightClock, alpha, k);
            curY += timeH;
        }

        if (hasGrid) {
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(0x5AFFFFFF, alpha));
            c.drawRect(left, curY, right, curY + Math.max(1f, 1f * k), fillPaint);

            float lblY = curY + 22f * k;
            float valY = curY + 48f * k;
            float iconSize = 18f * k;

            if (hasWx) {
                resetText(subPaint, monoLabel, 12f * k, withAlpha(0xC8FFFFFF, alpha), 0.18f, false);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                c.drawText("TEMP", left, lblY, subPaint);
                float iconW = ctx != null ? Symbols.width(ctx, st.weatherIcon, iconSize) : iconSize;
                if (ctx != null) {
                    Symbols.draw(ctx, c, st.weatherIcon, left + iconW * 0.5f, valY - 6f * k, iconSize, withAlpha(0xFAFFFFFF, alpha));
                }
                resetText(subPaint, monoLabel, 17.5f * k, withAlpha(0xFCFFFFFF, alpha), 0.03f, true);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                c.drawText(st.tempText, left + iconW + 6f * k, valY, subPaint);

                if (!st.conditionText.isEmpty()) {
                    float col2X = left + innerW * 0.39f;
                    resetText(subPaint, monoLabel, 12f * k, withAlpha(0xC8FFFFFF, alpha), 0.18f, false);
                    applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                    c.drawText("SKY", col2X, lblY, subPaint);
                    String skyShort = shortSkyCode(st.conditionText);
                    resetText(subPaint, monoLabel, 17.5f * k, withAlpha(0xFCFFFFFF, alpha), 0.03f, false);
                    applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                    c.drawText(skyShort, col2X, valY, subPaint);
                }
            }

            if (hasWorld) {
                String code = st.worldCode.isEmpty() ? "WORLD" : st.worldCode;
                resetText(subPaint, monoLabel, 12f * k, withAlpha(0xC8FFFFFF, alpha), 0.18f, false);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                float lw = subPaint.measureText(code);
                c.drawText(code, right - lw, lblY, subPaint);
                resetText(subPaint, monoLabel, 17.5f * k, withAlpha(0xFCFFFFFF, alpha), 0.03f, true);
                applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
                float vw = subPaint.measureText(st.worldTime);
                c.drawText(st.worldTime, right - vw, valY, subPaint);
            }
            subPaint.clearShadowLayer();
        }
    }

    private static String shortSkyCode(String cond) {
        if (cond == null || cond.trim().isEmpty()) return "CLEAR";
        String upper = cond.trim().toUpperCase(Locale.ROOT);
        if (upper.contains("THUNDER")) return "STORM";
        if (upper.contains("PARTLY")) return "CLOUDY";
        if (upper.contains("MOSTLY SUNNY")) return "SUNNY";
        if (upper.contains("MOSTLY CLEAR")) return "CLEAR";
        if (upper.contains("HEAVY RAIN")) return "RAIN";
        return upper.length() > 8 ? upper.substring(0, 8).trim() : upper;
    }

    // -------------------------------------------------------------------------
    // 09. WHISPER AIR (minimal) — Kyoto Gallery / Pure Photography Zen
    // -------------------------------------------------------------------------

    private void drawWhisperAir(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha) {
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && !st.dateLong.isEmpty();
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasFoot = hasDate || hasWx || hasWorld;

        Typeface airFace = safeFace(Ui.lightClean, safeFace(Ui.light, Ui.thin));
        float clockPx = WHISPER_AIR_CLOCK_PX * k;
        float colonLiftY = -5.5f * k;
        float colonTightenX = -4f * k;
        float timeW = 0f, timeH = 0f, timeTopOff = 0f;
        if (st.showClock) {
            resetText(textPaint, airFace, clockPx, withAlpha(0xFCFFFFFF, alpha), WHISPER_AIR_LETTER_SPACING, false);
            textPaint.getTextBounds(tp.digits, 0, tp.digits.length(), boundsA);
            timeW = Math.max(1f, measureDimmedColonTimeWidth(tp, airFace, clockPx, WHISPER_AIR_LETTER_SPACING,
                    colonTightenX, false, k));
            timeH = Math.max(1f, boundsA.height());
            timeTopOff = -boundsA.top;
        }

        float footW = 0f;
        float wxIconSize = 19f * k;
        float wxIconW = (hasWx && ctx != null) ? Symbols.width(ctx, st.weatherIcon, wxIconSize) : (hasWx ? wxIconSize : 0f);
        String worldStr = hasWorld ? ((st.worldCode.isEmpty() ? "" : st.worldCode + " ") + st.worldTime) : "";
        resetText(subPaint, safeFace(Ui.regular, Ui.medium), 18f * k, withAlpha(0xECFFFFFF, alpha), 0.015f, true);
        float dateW = hasDate ? subPaint.measureText(st.dateLong) : 0f;
        float wxW = hasWx ? (wxIconW + 7f * k + subPaint.measureText(st.tempText)) : 0f;
        float worldW = hasWorld ? subPaint.measureText(worldStr) : 0f;
        float sepW = 22f * k;
        int footParts = (hasDate ? 1 : 0) + (hasWx ? 1 : 0) + (hasWorld ? 1 : 0);
        if (hasFoot) {
            footW = dateW + wxW + worldW + Math.max(0, footParts - 1) * sepW;
        }

        float blockW = Math.max(timeW, footW);
        float footGap = (st.showClock && hasFoot) ? 14f * k : 0f;
        float footH = hasFoot ? 24f * k : 0f;
        float blockH = timeH + footGap + footH;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                80f * k, 64f * k, 54f * k,
                blockW, blockH, anchorOut);

        float left = anchorOut[0];
        float curY = anchorOut[1];
        float centerX = left + blockW * 0.5f;

        if (st.showClock) {
            drawDimmedColonTime(c, tp, airFace, clockPx, WHISPER_AIR_LETTER_SPACING,
                    centerX, curY + timeTopOff, 0,
                    withAlpha(0xFCFFFFFF, alpha), withAlpha(0xB8FFFFFF, alpha), colonLiftY, colonTightenX,
                    st.lightClock, alpha, k, false);
            curY += timeH + footGap;
        }

        if (hasFoot) {
            float fx = computeCenteredSublineX(left, blockW, footW);
            float fCy = curY + 11f * k;
            boolean needSep = false;
            resetText(subPaint, safeFace(Ui.regular, Ui.medium), 18f * k, withAlpha(0xECFFFFFF, alpha), 0.015f, true);
            applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
            if (hasDate) {
                c.drawText(st.dateLong, fx, fCy + Ui.halfCap(subPaint), subPaint);
                fx += dateW;
                needSep = true;
            }
            if (hasWx) {
                if (needSep) {
                    fx = drawZenDot(c, fx, fCy, sepW, withAlpha(0x8CFFFFFF, alpha), k);
                }
                if (ctx != null) {
                    Symbols.draw(ctx, c, st.weatherIcon, fx + wxIconW * 0.5f, fCy, wxIconSize, withAlpha(0xFAFFFFFF, alpha));
                }
                subPaint.setColor(withAlpha(0xFAFFFFFF, alpha));
                c.drawText(st.tempText, fx + wxIconW + 7f * k, fCy + Ui.halfCap(subPaint), subPaint);
                fx += wxW;
                needSep = true;
            }
            if (hasWorld) {
                if (needSep) {
                    fx = drawZenDot(c, fx, fCy, sepW, withAlpha(0x8CFFFFFF, alpha), k);
                }
                subPaint.setColor(withAlpha(0xECFFFFFF, alpha));
                c.drawText(worldStr, fx, fCy + Ui.halfCap(subPaint), subPaint);
            }
            subPaint.clearShadowLayer();
        }
    }

    // -------------------------------------------------------------------------
    // 10. BAUHAUS DIAL (bauhaus_dial) — Junghans Max Bill / Mondaine Sapphire Watch
    // -------------------------------------------------------------------------

    private void drawBauhausDial(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha,
            GlassSurfacePainter glassPainter) {
        int align = alignForPosition(pos);
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && (!st.weekdayShort.isEmpty() || !st.dayMonthShort.isEmpty());
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasComp = hasDate || hasWx || hasWorld;

        float dialD = st.showClock ? 216f * k : 0f;
        float compGap = (st.showClock && hasComp) ? 14f * k : 0f;
        float compH = hasComp ? 40f * k : 0f;

        String dateStr = hasDate ? (st.weekdayShort + " " + st.dayMonthShort).trim() : "";
        String worldStr = hasWorld ? ((st.worldCode.isEmpty() ? "" : st.worldCode + " ") + st.worldTime) : "";
        float wxIconSize = 18f * k;
        float wxIconW = (hasWx && ctx != null) ? Symbols.width(ctx, st.weatherIcon, wxIconSize) : (hasWx ? wxIconSize : 0f);
        Typeface sgMed = safeFace(Ui.spaceMedium, Ui.medium);

        float dateW = 0f, wxW = 0f, worldW = 0f;
        if (hasDate) {
            resetText(subPaint, sgMed, 13.5f * k, 0xFFFFFFFF, 0.12f, false);
            dateW = subPaint.measureText(dateStr);
        }
        if (hasWx) {
            resetText(subPaint, sgMed, 15.5f * k, 0xFFFFFFFF, 0.01f, true);
            wxW = wxIconW + 6f * k + subPaint.measureText(st.tempText);
        }
        if (hasWorld) {
            resetText(subPaint, sgMed, 13f * k, 0xFFFFFFFF, 0.08f, true);
            worldW = subPaint.measureText(worldStr);
        }
        int compParts = (hasDate ? 1 : 0) + (hasWx ? 1 : 0) + (hasWorld ? 1 : 0);
        float compW = hasComp ? (40f * k + dateW + wxW + worldW + Math.max(0, compParts - 1) * 28f * k) : 0f;

        float blockW = Math.max(dialD, compW);
        float blockH = dialD + compGap + compH;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                74f * k, 60f * k, 56f * k,
                blockW, blockH, anchorOut);

        float left = anchorOut[0];
        float curY = anchorOut[1];

        if (st.showClock) {
            float dialLeft = left + (blockW - dialD) * 0.5f;
            float cx = dialLeft + dialD * 0.5f;
            float cy = curY + dialD * 0.5f;
            float r = dialD * 0.5f;

            // Circular smoked Liquid Glass sapphire watch housing
            rectA.set(dialLeft, curY, dialLeft + dialD, curY + dialD);
            int dialTint = computeAdaptiveGlassTint(0x0D131D, 0.48f, 0.80f, st.lightClock);
            drawGlassSurface(c, rectA, r, dialTint, 0.82f, 12f * k, alpha, k, glassPainter);

            // Outer brushed sapphire bezel ring
            strokePaint.setShader(null);
            strokePaint.setStrokeWidth(Math.max(1.2f, 1.6f * k));
            strokePaint.setColor(withAlpha(0x58FFFFFF, alpha));
            c.drawCircle(cx, cy, r - 0.8f * k, strokePaint);

            // 60 Swiss minute indices + 12 elongated baton hour indices (bold at 12/3/6/9)
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            float rOut = r * 0.87f;
            for (int i = 0; i < 60; i++) {
                double rad = Math.toRadians(i * 6.0 - 90.0);
                boolean isQ = (i % 15 == 0);
                boolean isH = (i % 5 == 0);
                float rIn = isQ ? r * 0.70f : (isH ? r * 0.755f : r * 0.82f);
                strokePaint.setStrokeWidth(Math.max(1f, (isQ ? 3.0f : (isH ? 2.0f : 1.0f)) * k));
                strokePaint.setColor(withAlpha(isQ ? 0xF8FFFFFF : (isH ? 0xD8FFFFFF : 0x58FFFFFF), alpha));
                float cos = (float) Math.cos(rad);
                float sin = (float) Math.sin(rad);
                c.drawLine(cx + rIn * cos, cy + rIn * sin, cx + rOut * cos, cy + rOut * sin, strokePaint);
            }

            // Watchmaker micro-signature at 6 o'clock
            resetText(subPaint, sgMed, 9.5f * k, withAlpha(0x90FFFFFF, alpha), 0.24f, false);
            float brandW = subPaint.measureText("SOAR");
            c.drawText("SOAR", cx - brandW * 0.5f, cy + r * 0.48f, subPaint);

            // Precision tapered hour & minute hands
            computeAnalogAngles(tp, analogAngles);
            drawWatchHand(c, cx, cy, analogAngles[0], r * 0.54f, r * 0.12f, 2.8f * k, 1.7f * k,
                    withAlpha(0xFFFBF8F1, alpha), alpha, k);
            drawWatchHand(c, cx, cy, analogAngles[1], r * 0.79f, r * 0.15f, 2.0f * k, 1.1f * k,
                    withAlpha(0xFFFFFFFF, alpha), alpha, k);

            // Signature Mondaine / Braun vermilion center jewel cap
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(0xFF14181F, alpha));
            c.drawCircle(cx, cy, Math.max(3f, 7.2f * k), fillPaint);
            fillPaint.setColor(withAlpha(BRAUN_VERMILION, alpha));
            c.drawCircle(cx, cy, Math.max(2.5f, 5.8f * k), fillPaint);
            fillPaint.setColor(withAlpha(0xFFFFD3BF, alpha));
            c.drawCircle(cx, cy, Math.max(1f, 2.0f * k), fillPaint);

            curY += dialD + compGap;
        }

        if (hasComp) {
            float cl = alignedX(left, blockW, compW, align == 0 ? 0 : (st.showClock ? 0 : align));
            rectA.set(cl, curY, cl + compW, curY + compH);
            int compTint = computeAdaptiveGlassTint(0x0C121B, 0.52f, 0.84f, st.lightClock);
            drawGlassSurface(c, rectA, compH * 0.5f, compTint, 0.64f, 8f * k, alpha, k, glassPainter);

            float cx = cl + 20f * k;
            float cy = rectA.centerY();
            boolean needDiv = false;
            if (hasDate) {
                resetText(subPaint, sgMed, 13.5f * k, withAlpha(0xF0FFFFFF, alpha), 0.12f, false);
                c.drawText(dateStr, cx, cy + Ui.halfCap(subPaint), subPaint);
                cx += dateW;
                needDiv = true;
            }
            if (hasWx) {
                if (needDiv) cx = drawVerticalHairline(c, cx, cy, 14f * k, 28f * k, withAlpha(0x46FFFFFF, alpha), k);
                if (ctx != null) {
                    Symbols.draw(ctx, c, st.weatherIcon, cx + wxIconW * 0.5f, cy, wxIconSize, withAlpha(0xFAFFFFFF, alpha));
                }
                cx += wxIconW + 6f * k;
                resetText(subPaint, sgMed, 15.5f * k, withAlpha(0xFCFFFFFF, alpha), 0.01f, true);
                c.drawText(st.tempText, cx, cy + Ui.halfCap(subPaint), subPaint);
                cx += subPaint.measureText(st.tempText);
                needDiv = true;
            }
            if (hasWorld) {
                if (needDiv) cx = drawVerticalHairline(c, cx, cy, 14f * k, 28f * k, withAlpha(0x46FFFFFF, alpha), k);
                resetText(subPaint, sgMed, 13f * k, withAlpha(0xCCFFFFFF, alpha), 0.08f, true);
                c.drawText(worldStr, cx, cy + Ui.halfCap(subPaint), subPaint);
            }
        }
    }

    private void drawWatchHand(
            Canvas c, float cx, float cy, float angleDeg,
            float tipLen, float tailLen, float baseHalfW, float tipHalfW,
            int color, float alpha, float k) {
        c.save();
        c.rotate(angleDeg, cx, cy);
        handPath.reset();
        handPath.moveTo(cx - baseHalfW, cy + tailLen);
        handPath.lineTo(cx - tipHalfW, cy - tipLen + 4f * k);
        handPath.lineTo(cx, cy - tipLen);
        handPath.lineTo(cx + tipHalfW, cy - tipLen + 4f * k);
        handPath.lineTo(cx + baseHalfW, cy + tailLen);
        handPath.close();
        fillPaint.setShader(null);
        fillPaint.setColor(withAlpha(0x66000000, alpha));
        c.save();
        c.translate(0f, 2f * k);
        c.drawPath(handPath, fillPaint);
        c.restore();
        fillPaint.setColor(color);
        c.drawPath(handPath, fillPaint);
        c.restore();
    }

    // -------------------------------------------------------------------------
    // 11. GALLERY PLAQUE (gallery_plaque) — Framed Louvre Obsidian & Champagne Serif
    // -------------------------------------------------------------------------

    private void drawGalleryPlaque(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha) {
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && (!st.weekdayShort.isEmpty() || !st.dayMonthShort.isEmpty());
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasHead = hasDate || hasWorld;
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();
        boolean hasHL = hasWx && !st.highText.isEmpty() && !st.lowText.isEmpty();

        float frameInset = 8f * k;
        float padX = 26f * k;
        float padTop = 22f * k;
        float padBot = 20f * k;
        float cardW = 392f * k;

        Typeface plaqueSerif = safeFace(Ui.serifSemiBold, safeFace(Ui.serifMedium, Typeface.SERIF));
        float headH = hasHead ? 30f * k : 0f;
        float timeH = 0f, timeTopOff = 0f;
        if (st.showClock) {
            resetText(textPaint, plaqueSerif, 120f * k, IVORY_PRIMARY, -0.02f, true);
            textPaint.getTextBounds(tp.digits, 0, tp.digits.length(), boundsA);
            timeH = Math.max(1f, boundsA.height()) + 34f * k;
            timeTopOff = -boundsA.top + 17f * k;
            cardW = Math.max(cardW, boundsA.width() + 2 * (frameInset + padX) + (!tp.ampm.isEmpty() ? 42f * k : 0f));
        }
        float footH = hasWx ? 54f * k : 0f;
        float cardH = 2 * frameInset + padTop + headH + timeH + footH + padBot;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                74f * k, 64f * k, 58f * k,
                cardW, cardH, anchorOut);

        float left = anchorOut[0];
        float top = anchorOut[1];

        // Outer matte museum-obsidian slab
        rectA.set(left, top, left + cardW, top + cardH);
        fillPaint.setShader(null);
        fillPaint.setColor(withAlpha(0xE2101114, alpha));
        c.drawRoundRect(rectA, 14f * k, 14f * k, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setStrokeWidth(Math.max(1f, 1.2f * k));
        strokePaint.setColor(withAlpha(CHAMPAGNE_BORDER, alpha));
        c.drawRoundRect(rectA, 14f * k, 14f * k, strokePaint);

        // Inset warm champagne-gold museum double hairline border
        rectB.set(left + frameInset, top + frameInset, left + cardW - frameInset, top + cardH - frameInset);
        strokePaint.setStrokeWidth(Math.max(1f, 1.0f * k));
        strokePaint.setColor(withAlpha(CHAMPAGNE_INNER, alpha));
        c.drawRoundRect(rectB, 9f * k, 9f * k, strokePaint);

        float inL = left + frameInset + padX;
        float inR = left + cardW - frameInset - padX;
        float curY = top + frameInset + padTop;

        if (hasHead) {
            float hy = curY + 8f * k;
            if (hasDate) {
                String dStr = (st.weekdayShort + " \u00B7 " + st.dayMonthShort).trim();
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 12.5f * k, withAlpha(CHAMPAGNE_GOLD, alpha), 0.20f, false);
                c.drawText(dStr, inL, hy + Ui.halfCap(subPaint), subPaint);
            }
            if (hasWorld) {
                String wStr = (st.worldCode.isEmpty() ? "" : st.worldCode + " ") + st.worldTime;
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 12.5f * k, withAlpha(0xBAFAF6EC, alpha), 0.14f, true);
                c.drawText(wStr, inR - subPaint.measureText(wStr), hy + Ui.halfCap(subPaint), subPaint);
            }
            fillPaint.setColor(withAlpha(CHAMPAGNE_INNER, alpha));
            c.drawRect(inL, curY + headH - 1f * k, inR, curY + headH, fillPaint);
            curY += headH;
        }

        if (st.showClock) {
            drawDimmedColonTime(c, tp, plaqueSerif, 120f * k, -0.02f,
                    inL, curY + timeTopOff, -1,
                    withAlpha(IVORY_PRIMARY, alpha), withAlpha(CHAMPAGNE_GOLD, alpha), -8f * k, 0f,
                    -1f, alpha, k);
            curY += timeH;
        }

        if (hasWx) {
            fillPaint.setColor(withAlpha(CHAMPAGNE_INNER, alpha));
            c.drawRect(inL, curY, inR, curY + Math.max(1f, 1f * k), fillPaint);
            float fCy = curY + 30f * k;
            float iconSize = 23f * k;
            float iconW = ctx != null ? Symbols.width(ctx, st.weatherIcon, iconSize) : iconSize;
            float x = inL;
            if (ctx != null) {
                Symbols.draw(ctx, c, st.weatherIcon, x + iconW * 0.5f, fCy, iconSize, withAlpha(CHAMPAGNE_GOLD, alpha));
            }
            x += iconW + 10f * k;
            resetText(subPaint, plaqueSerif, 29f * k, withAlpha(IVORY_PRIMARY, alpha), 0f, true);
            c.drawText(st.tempText, x, fCy + Ui.halfCap(subPaint), subPaint);
            x += subPaint.measureText(st.tempText);
            if (!st.conditionText.isEmpty()) {
                x += 9f * k;
                float availW = Math.max(20f * k, (hasHL ? (inR - 58f * k) : inR) - x);
                resetText(subPaint, safeFace(Ui.serifItalic, Typeface.SERIF), 22f * k, withAlpha(0xDCFAF6EC, alpha), 0.01f, false);
                c.drawText(ellipsize(st.conditionText, subPaint, availW), x, fCy + Ui.halfCap(subPaint), subPaint);
            }
            if (hasHL) {
                drawLabeledRightValue(c, "H ", st.highText, inR, curY + 25f * k, 12.5f * k,
                        withAlpha(0xCCDFC89F, alpha), withAlpha(IVORY_PRIMARY, alpha));
                drawLabeledRightValue(c, "L ", st.lowText, inR, curY + 44f * k, 12.5f * k,
                        withAlpha(0xCCDFC89F, alpha), withAlpha(IVORY_PRIMARY, alpha));
            }
        }
    }

    // -------------------------------------------------------------------------
    // 12. AMBER STUDIO (amber_studio) — Teenage Engineering / Hi-Fi Tungsten Instrument
    // -------------------------------------------------------------------------

    private void drawAmberStudio(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha) {
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && (!st.weekdayShort.isEmpty() || !st.dayMonthShort.isEmpty());
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasTop = hasDate || hasWorld || st.showClock;
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();

        float padX = 26f * k;
        float padTop = 20f * k;
        float padBot = 20f * k;
        float unitW = hasWx && st.showClock ? 446f * k : 320f * k;
        float topH = hasTop ? 28f * k : 0f;
        float midH = (st.showClock || hasWx) ? 94f * k : 0f;
        float unitH = padTop + topH + midH + padBot;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                74f * k, 62f * k, 54f * k,
                unitW, unitH, anchorOut);

        float left = anchorOut[0];
        float top = anchorOut[1];
        float right = left + unitW;
        float bot = top + unitH;

        // Matte satin-black brushed studio aluminum housing
        if (cachedAmberGrad == null || cachedAmberTop != top || cachedAmberBot != bot) {
            cachedAmberTop = top;
            cachedAmberBot = bot;
            cachedAmberGrad = new LinearGradient(left, top, left, bot,
                    new int[] {0xEC181613, 0xF00E0D0B}, null, Shader.TileMode.CLAMP);
        }
        rectA.set(left, top, right, bot);
        fillPaint.setShader(cachedAmberGrad);
        fillPaint.setAlpha(Math.round(255f * alpha));
        c.drawRoundRect(rectA, 20f * k, 20f * k, fillPaint);
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);

        strokePaint.setShader(null);
        strokePaint.setStrokeWidth(Math.max(1f, 1.2f * k));
        strokePaint.setColor(withAlpha(0x48FFC478, alpha));
        c.drawRoundRect(rectA, 20f * k, 20f * k, strokePaint);

        float inL = left + padX;
        float inR = right - padX;
        float curY = top + padTop;

        if (hasTop) {
            float hy = curY + 8f * k;
            fillPaint.setColor(withAlpha(TUNGSTEN_AMBER, alpha));
            c.drawCircle(inL + 3.5f * k, hy, Math.max(2f, 3.6f * k), fillPaint);

            String leftTag = hasDate ? (st.weekdayShort + " \u00B7 " + st.dayMonthShort).trim() : "LOCAL";
            resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 11.5f * k, withAlpha(0xE6FFCC86, alpha), 0.16f, false);
            c.drawText(leftTag, inL + 15f * k, hy + Ui.halfCap(subPaint), subPaint);

            if (hasWorld) {
                String wStr = (st.worldCode.isEmpty() ? "" : st.worldCode + " ") + st.worldTime;
                resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 12f * k, withAlpha(0xB4F7EFE4, alpha), 0.12f, true);
                c.drawText(wStr, inR - subPaint.measureText(wStr), hy + Ui.halfCap(subPaint), subPaint);
            }

            fillPaint.setColor(withAlpha(0x30FFC478, alpha));
            c.drawRect(inL, curY + topH - 1f * k, inR, curY + topH, fillPaint);
            curY += topH;
        }

        if (st.showClock) {
            Typeface studioFace = safeFace(Ui.spaceMedium, Ui.displayMedium);
            resetText(textPaint, studioFace, 94f * k, TUNGSTEN_AMBER, -0.03f, true);
            textPaint.getTextBounds(tp.digits, 0, tp.digits.length(), boundsA);
            float baseY = curY + (midH - boundsA.height()) * 0.5f - boundsA.top + 5f * k;
            drawDimmedColonTime(c, tp, studioFace, 94f * k, -0.03f,
                    inL, baseY, -1,
                    withAlpha(TUNGSTEN_AMBER, alpha), withAlpha(0xAAFFBA60, alpha), -5f * k, 0f,
                    -1f, alpha, k);
        }

        if (hasWx) {
            float wxMidY = curY + midH * 0.50f;
            float iconSize = 24f * k;
            float iconW = ctx != null ? Symbols.width(ctx, st.weatherIcon, iconSize) : iconSize;
            resetText(subPaint, safeFace(Ui.spaceMedium, Ui.medium), 32f * k, withAlpha(TUNGSTEN_CREAM, alpha), -0.02f, true);
            float tempW = subPaint.measureText(st.tempText);
            float rowW = iconW + 8f * k + tempW;
            float rx = st.showClock ? (inR - rowW) : inL;
            if (ctx != null) {
                Symbols.draw(ctx, c, st.weatherIcon, rx + iconW * 0.5f, wxMidY - 7f * k, iconSize, withAlpha(TUNGSTEN_AMBER, alpha));
            }
            c.drawText(st.tempText, rx + iconW + 8f * k, wxMidY + 3f * k, subPaint);
            if (!st.conditionText.isEmpty()) {
                String condU = st.conditionText.toUpperCase(Locale.ROOT);
                resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 11f * k, withAlpha(0xBCF7EFE4, alpha), 0.12f, false);
                String fitted = ellipsize(condU, subPaint, 150f * k);
                float cw = subPaint.measureText(fitted);
                c.drawText(fitted, st.showClock ? (inR - cw) : inL, wxMidY + 25f * k, subPaint);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 13. EDITORIAL BOLD (editorial_bold) — Kinfolk / Playfair Cover + Smoked Ribbon
    // -------------------------------------------------------------------------

    private void drawEditorialBold(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha,
            GlassSurfacePainter glassPainter) {
        int align = alignForPosition(pos);
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && !st.dateLong.isEmpty();
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();
        boolean hasRibbon = hasWx || hasWorld;

        Typeface playBold = safeFace(Ui.playfairSemiBold, safeFace(Ui.serifSemiBold, Typeface.SERIF));
        Typeface playItal = safeFace(Ui.playfairItalic, safeFace(Ui.serifItalic, Typeface.SERIF));

        String mast = hasDate ? st.dateLong.replace(",", " \u00B7").toUpperCase(Locale.ROOT) : "";
        float mastW = 0f, mastH = hasDate ? 20f * k : 0f;
        if (hasDate) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 14f * k, 0xFFFDF8, 0.26f, false);
            mastW = subPaint.measureText(mast) + 96f * k;
        }

        float clockW = 0f, clockH = 0f, clockTopOff = 0f;
        if (st.showClock) {
            resetText(textPaint, playBold, 184f * k, 0xFFFFFDF8, -0.02f, true);
            textPaint.getTextBounds(tp.digits, 0, tp.digits.length(), boundsA);
            clockW = Math.max(1f, boundsA.width()) + (!tp.ampm.isEmpty() ? 42f * k : 0f);
            clockH = Math.max(1f, boundsA.height());
            clockTopOff = -boundsA.top;
        }

        float ribW = 0f, ribH = hasRibbon ? 46f * k : 0f;
        float wxIconSize = 20f * k;
        float wxIconW = (hasWx && ctx != null) ? Symbols.width(ctx, st.weatherIcon, wxIconSize) : (hasWx ? wxIconSize : 0f);
        float wxTempW = 0f, wxCondW = 0f, worldW = 0f;
        String worldStr = hasWorld ? ((st.worldCode.isEmpty() ? "" : st.worldCode + " ") + st.worldTime) : "";
        if (hasWx) {
            resetText(subPaint, playBold, 23f * k, 0xFFFFFDF8, 0f, true);
            wxTempW = subPaint.measureText(st.tempText);
            if (!st.conditionText.isEmpty()) {
                resetText(subPaint, playItal, 21f * k, 0xE6FFFDF8, 0.01f, false);
                wxCondW = subPaint.measureText(st.conditionText);
            }
        }
        if (hasWorld) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 13.5f * k, 0xE6FFFDF8, 0.14f, true);
            worldW = subPaint.measureText(worldStr);
        }
        if (hasRibbon) {
            float contentW = 0f;
            if (hasWx) contentW += wxIconW + 9f * k + wxTempW + (wxCondW > 0f ? 8f * k + wxCondW : 0f);
            if (hasWx && hasWorld) contentW += 36f * k;
            if (hasWorld) contentW += worldW;
            ribW = contentW + 52f * k;
        }

        float mastGap = (hasDate && st.showClock) ? 14f * k : 0f;
        float ribGap = (hasRibbon && st.showClock) ? 20f * k : 0f;
        float blockW = Math.max(Math.max(mastW, clockW), ribW);
        float blockH = mastH + mastGap + clockH + ribGap + ribH;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                78f * k, 54f * k, 56f * k,
                blockW, blockH, anchorOut);

        float left = anchorOut[0];
        float curY = anchorOut[1];

        if (hasDate) {
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 14f * k, withAlpha(0xFAFFFDF8, alpha), 0.26f, false);
            applyOpticalLift(subPaint, st.lightClock, false, alpha, k);
            float txtW = subPaint.measureText(mast);
            float lineW = 32f * k;
            float rowW = txtW + 2 * (lineW + 16f * k);
            float rx = alignedX(left, blockW, rowW, align);
            float cy = curY + 10f * k;
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(0xBAFFFDF8, alpha));
            c.drawRect(rx, cy, rx + lineW, cy + Math.max(1.5f, 1.5f * k), fillPaint);
            c.drawText(mast, rx + lineW + 16f * k, cy + Ui.halfCap(subPaint), subPaint);
            c.drawRect(rx + lineW + 32f * k + txtW, cy, rx + rowW, cy + Math.max(1.5f, 1.5f * k), fillPaint);
            subPaint.clearShadowLayer();
            curY += mastH + mastGap;
        }

        if (st.showClock) {
            float anchorX = align < 0 ? left : (align == 0 ? left + blockW * 0.5f : left + blockW);
            drawDimmedColonTime(c, tp, playBold, 184f * k, -0.02f,
                    anchorX, curY + clockTopOff, align,
                    withAlpha(0xFFFFFDF8, alpha), withAlpha(0xCAFFFDF8, alpha), -10f * k, 0f,
                    st.lightClock, alpha, k);
            curY += clockH + ribGap;
        }

        if (hasRibbon) {
            float rx = alignedX(left, blockW, ribW, align);
            rectA.set(rx, curY, rx + ribW, curY + ribH);
            int ribTint = computeAdaptiveGlassTint(0x0E0F12, 0.48f, 0.80f, st.lightClock);
            drawGlassSurface(c, rectA, ribH * 0.5f, ribTint, 0.62f, 9f * k, alpha, k, glassPainter);

            float cx = rx + 26f * k;
            float cy = rectA.centerY();
            if (hasWx) {
                if (ctx != null) {
                    Symbols.draw(ctx, c, st.weatherIcon, cx + wxIconW * 0.5f, cy, wxIconSize, withAlpha(0xFFFFFDF8, alpha));
                }
                cx += wxIconW + 9f * k;
                resetText(subPaint, playBold, 23f * k, withAlpha(0xFFFFFDF8, alpha), 0f, true);
                c.drawText(st.tempText, cx, cy + Ui.halfCap(subPaint), subPaint);
                cx += wxTempW;
                if (wxCondW > 0f) {
                    cx += 8f * k;
                    resetText(subPaint, playItal, 21f * k, withAlpha(0xEAFFFDF8, alpha), 0.01f, false);
                    c.drawText(st.conditionText, cx, cy + Ui.halfCap(subPaint), subPaint);
                    cx += wxCondW;
                }
            }
            if (hasWx && hasWorld) {
                cx = drawVerticalHairline(c, cx, cy, 16f * k, 36f * k, withAlpha(0x4EFFFDF8, alpha), k);
            }
            if (hasWorld) {
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 13.5f * k, withAlpha(0xECFFFDF8, alpha), 0.14f, true);
                c.drawText(worldStr, cx, cy + Ui.halfCap(subPaint), subPaint);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 14. LIQUID TOTEM (vertical_monolith) — Tadao Ando / Polestar Vertical Glass Column
    // -------------------------------------------------------------------------

    private void drawLiquidTotem(
            Context ctx, Canvas c,
            float boxL, float boxT, float boxW, float boxH, float k,
            String pos, OverlayState st, float alpha,
            GlassSurfacePainter glassPainter) {
        TimeParts tp = parseTimeParts(st.clockText);
        boolean hasDate = st.showDate && (!st.weekdayShort.isEmpty() || !st.dayMonthShort.isEmpty());
        boolean hasWx = st.showWeather && st.hasWeather && !st.tempText.isEmpty();
        boolean hasWorld = st.showWorldClock && !st.worldTime.isEmpty();

        float colW = 160f * k;
        float padTop = 22f * k;
        float padBot = 20f * k;
        float dateH = hasDate ? 38f * k : 0f;
        float topRuleH = (hasDate && (st.showClock || hasWx || hasWorld)) ? 32f * k : 0f;

        Typeface sgSemi = safeFace(Ui.spaceSemiBold, Ui.displaySemibold);
        Typeface sgLight = safeFace(Ui.spaceLight, Ui.light);
        Typeface sgMed = safeFace(Ui.spaceMedium, Ui.medium);

        float clockH = 0f, hhH = 0f, mmH = 0f, hhTopOff = 0f, mmTopOff = 0f;
        float tickSpace = 24f * k;
        if (st.showClock) {
            resetText(textPaint, sgSemi, 94f * k, 0xFFFFFFFF, -0.03f, true);
            textPaint.getTextBounds(tp.hour, 0, tp.hour.length(), boundsA);
            hhH = Math.max(1f, boundsA.height());
            hhTopOff = -boundsA.top;
            resetText(textPaint, sgLight, 94f * k, TOTEM_ICE, -0.03f, true);
            textPaint.getTextBounds(tp.minute, 0, tp.minute.length(), boundsB);
            mmH = Math.max(1f, boundsB.height());
            mmTopOff = -boundsB.top;
            clockH = hhH + tickSpace + mmH;
        }
        float botRuleH = (st.showClock && (hasWx || hasWorld)) ? 32f * k : 0f;
        float wxH = hasWx ? (st.conditionText.isEmpty() ? 30f * k : 48f * k) : 0f;
        float worldGap = (hasWx && hasWorld) ? 14f * k : 0f;
        float worldH = hasWorld ? 28f * k : 0f;

        float colH = padTop + dateH + topRuleH + clockH + botRuleH + wxH + worldGap + worldH + padBot;

        computeAnchorOrigin(pos, boxL, boxT, boxW, boxH,
                74f * k, 60f * k, 56f * k,
                colW, colH, anchorOut);

        float left = anchorOut[0];
        float top = anchorOut[1];
        float cx = left + colW * 0.5f;

        rectA.set(left, top, left + colW, top + colH);
        int totemTint = computeAdaptiveGlassTint(0x0D1624, 0.44f, 0.78f, st.lightClock);
        drawGlassSurface(c, rectA, 28f * k, totemTint, 0.80f, 13f * k, alpha, k, glassPainter);

        float curY = top + padTop;
        if (hasDate) {
            resetText(subPaint, sgSemi, 15f * k, withAlpha(0xFAFFFFFF, alpha), 0.20f, false);
            float dw = subPaint.measureText(st.weekdayShort);
            c.drawText(st.weekdayShort, cx - dw * 0.5f, curY + 14f * k, subPaint);

            resetText(subPaint, safeFace(Ui.medium, Ui.regular), 12f * k, withAlpha(0xC2FFFFFF, alpha), 0.16f, false);
            float dmw = subPaint.measureText(st.dayMonthShort);
            c.drawText(st.dayMonthShort, cx - dmw * 0.5f, curY + 34f * k, subPaint);
            curY += dateH;
        }

        if (topRuleH > 0f) {
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(0x42FFFFFF, alpha));
            c.drawRect(cx - 23f * k, curY + topRuleH * 0.5f, cx + 23f * k, curY + topRuleH * 0.5f + Math.max(1f, 1f * k), fillPaint);
            curY += topRuleH;
        }

        if (st.showClock) {
            resetText(textPaint, sgSemi, 94f * k, withAlpha(0xFFFFFFFF, alpha), -0.03f, true);
            textPaint.getTextBounds(tp.hour, 0, tp.hour.length(), boundsA);
            c.drawText(tp.hour, cx - boundsA.width() * 0.5f - boundsA.left, curY + hhTopOff, textPaint);
            curY += hhH;

            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(TOTEM_TICK, alpha));
            rectB.set(cx - 13f * k, curY + tickSpace * 0.5f - 1f * k, cx + 13f * k, curY + tickSpace * 0.5f + 1f * k);
            c.drawRoundRect(rectB, 1f * k, 1f * k, fillPaint);
            curY += tickSpace;

            resetText(textPaint, sgLight, 94f * k, withAlpha(TOTEM_ICE, alpha), -0.03f, true);
            textPaint.getTextBounds(tp.minute, 0, tp.minute.length(), boundsB);
            c.drawText(tp.minute, cx - boundsB.width() * 0.5f - boundsB.left, curY + mmTopOff, textPaint);
            curY += mmH;
        }

        if (botRuleH > 0f) {
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(0x42FFFFFF, alpha));
            c.drawRect(cx - 23f * k, curY + botRuleH * 0.5f, cx + 23f * k, curY + botRuleH * 0.5f + Math.max(1f, 1f * k), fillPaint);
            curY += botRuleH;
        }

        if (hasWx) {
            float iconSize = 22f * k;
            float iconW = ctx != null ? Symbols.width(ctx, st.weatherIcon, iconSize) : iconSize;
            resetText(subPaint, sgMed, 25f * k, withAlpha(0xFCFFFFFF, alpha), -0.01f, true);
            float tempW = subPaint.measureText(st.tempText);
            float rowW = iconW + 7f * k + tempW;
            float rx = cx - rowW * 0.5f;
            float wy = curY + 14f * k;
            if (ctx != null) {
                Symbols.draw(ctx, c, st.weatherIcon, rx + iconW * 0.5f, wy, iconSize, withAlpha(0xFAFFFFFF, alpha));
            }
            c.drawText(st.tempText, rx + iconW + 7f * k, wy + Ui.halfCap(subPaint), subPaint);
            if (!st.conditionText.isEmpty()) {
                String skyShort = shortSkyCode(st.conditionText);
                resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 11f * k, withAlpha(0xCCFFFFFF, alpha), 0.16f, false);
                float cw = subPaint.measureText(skyShort);
                c.drawText(skyShort, cx - cw * 0.5f, curY + 42f * k, subPaint);
            }
            curY += wxH + worldGap;
        }

        if (hasWorld) {
            String wStr = (st.worldCode.isEmpty() ? "" : st.worldCode + " ") + st.worldTime;
            resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 11.5f * k, withAlpha(0xE8FFFFFF, alpha), 0.10f, true);
            float ww = subPaint.measureText(wStr);
            float chipW = Math.min(colW - 24f * k, ww + 24f * k);
            rectB.set(cx - chipW * 0.5f, curY, cx + chipW * 0.5f, curY + worldH);
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(0x20FFFFFF, alpha));
            c.drawRoundRect(rectB, worldH * 0.5f, worldH * 0.5f, fillPaint);
            strokePaint.setStrokeWidth(Math.max(1f, 1f * k));
            strokePaint.setColor(withAlpha(0x30FFFFFF, alpha));
            c.drawRoundRect(rectB, worldH * 0.5f, worldH * 0.5f, strokePaint);
            c.drawText(wStr, cx - ww * 0.5f, rectB.centerY() + Ui.halfCap(subPaint), subPaint);
        }
    }

    // -------------------------------------------------------------------------
    // MARK: - Style-Matched Two-Tier Artwork Caption Renderer
    // -------------------------------------------------------------------------

    /**
     * Renders the style-harmonized two-tier artwork caption (Location/Title + quiet Artist without "Photo by")
     * anchored cleanly in the non-colliding bottom corner ({@link #resolveCaptionCorner(String)}).
     */
    public void drawCaptionOverlay(
            Canvas c,
            float boxL, float boxT, float boxW, float boxH,
            OverlayState st,
            float alpha,
            float translateY,
            GlassSurfacePainter glassPainter) {
        if (c == null || st == null || boxW <= 0f || boxH <= 0f || alpha <= 0.004f) return;
        if (st.captionPrimary.isEmpty() && st.captionSecondary.isEmpty()) return;
        ensureInit();
        float k = boxW / 1920f;
        String style = normalizeStyle(st.style);
        String clockPos = resolveEffectivePosition(style, st.positionPref);
        String capCorner = resolveCaptionCorner(clockPos);
        boolean rightSide = POS_BOTTOM_RIGHT.equals(capCorner);
        float maxW = Math.min(760f * k, boxW * (isBottomPosition(clockPos) ? 0.44f : 0.62f));

        String line1 = !st.captionPrimary.isEmpty() ? st.captionPrimary : st.captionSecondary;
        String line2 = !st.captionPrimary.isEmpty() ? st.captionSecondary : "";

        c.save();
        if (translateY != 0f) c.translate(0f, translateY);
        try {
            if (STYLE_GLASS_ATELIER.equals(style)) {
                // Matching adaptive Liquid Glass plaque
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 17.5f * k, withAlpha(0xFAFFFFFF, alpha), 0.005f, false);
                String t1 = ellipsize(line1, subPaint, maxW - 44f * k);
                float w1 = subPaint.measureText(t1);
                float w2 = 0f;
                String t2 = "";
                if (!line2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.regular, Ui.medium), 13.5f * k, withAlpha(0xCCFFFFFF, alpha), 0.02f, false);
                    t2 = ellipsize(line2, subPaint, maxW - 44f * k);
                    w2 = subPaint.measureText(t2);
                }
                float padX = 22f * k, padY = 13f * k;
                float pW = Math.max(w1, w2) + 2 * padX;
                float pH = (line2.isEmpty() ? 22f * k : 40f * k) + 2 * padY;
                float pL = rightSide ? (boxL + boxW - 72f * k - pW) : (boxL + 72f * k);
                float pT = boxT + boxH - 56f * k - pH;
                rectA.set(pL, pT, pL + pW, pT + pH);
                int capTint = computeAdaptiveGlassTint(0x0C1520, 0.40f, 0.74f, st.lightCaption);
                drawGlassSurface(c, rectA, 18f * k, capTint, 0.56f, 8f * k, alpha, k, glassPainter);
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 17.5f * k, withAlpha(0xFAFFFFFF, alpha), 0.005f, false);
                c.drawText(t1, rightSide ? (pL + pW - padX - w1) : (pL + padX), pT + padY + 16f * k, subPaint);
                if (!t2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.regular, Ui.medium), 13.5f * k, withAlpha(0xCCFFFFFF, alpha), 0.02f, false);
                    c.drawText(t2, rightSide ? (pL + pW - padX - w2) : (pL + padX), pT + padY + 35f * k, subPaint);
                }
            } else if (STYLE_GALLERY_PLAQUE.equals(style)) {
                // Miniature double-framed museum obsidian & champagne exhibition placard
                resetText(subPaint, safeFace(Ui.serifItalic, Typeface.SERIF), 25f * k, withAlpha(IVORY_PRIMARY, alpha), 0.005f, false);
                String t1 = ellipsize(line1, subPaint, maxW - 52f * k);
                float w1 = subPaint.measureText(t1);
                String t2 = "";
                float w2 = 0f;
                if (!line2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 11.5f * k, withAlpha(CHAMPAGNE_GOLD, alpha), 0.18f, false);
                    t2 = ellipsize(line2.toUpperCase(Locale.ROOT), subPaint, maxW - 52f * k);
                    w2 = subPaint.measureText(t2);
                }
                float inset = 6f * k, padX = 18f * k, padY = 10f * k;
                float pW = Math.max(w1, w2) + 2 * (inset + padX);
                float pH = (t2.isEmpty() ? 24f * k : 44f * k) + 2 * (inset + padY);
                float pL = rightSide ? (boxL + boxW - 74f * k - pW) : (boxL + 74f * k);
                float pT = boxT + boxH - 56f * k - pH;
                rectA.set(pL, pT, pL + pW, pT + pH);
                fillPaint.setShader(null);
                fillPaint.setColor(withAlpha(0xDE101114, alpha));
                c.drawRoundRect(rectA, 10f * k, 10f * k, fillPaint);
                strokePaint.setStrokeWidth(Math.max(1f, 1.1f * k));
                strokePaint.setColor(withAlpha(CHAMPAGNE_BORDER, alpha));
                c.drawRoundRect(rectA, 10f * k, 10f * k, strokePaint);
                rectB.set(pL + inset, pT + inset, pL + pW - inset, pT + pH - inset);
                strokePaint.setColor(withAlpha(CHAMPAGNE_INNER, alpha));
                c.drawRoundRect(rectB, 6f * k, 6f * k, strokePaint);
                float txL = pL + inset + padX;
                float txR = pL + pW - inset - padX;
                resetText(subPaint, safeFace(Ui.serifItalic, Typeface.SERIF), 25f * k, withAlpha(IVORY_PRIMARY, alpha), 0.005f, false);
                c.drawText(t1, rightSide ? (txR - w1) : txL, pT + inset + padY + 19f * k, subPaint);
                if (!t2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 11.5f * k, withAlpha(CHAMPAGNE_GOLD, alpha), 0.18f, false);
                    c.drawText(t2, rightSide ? (txR - w2) : txL, pT + inset + padY + 38f * k, subPaint);
                }
            } else if (STYLE_AMBER_STUDIO.equals(style)) {
                // Matched anodized studio nameplate with tungsten-amber vertical notch
                resetText(subPaint, safeFace(Ui.spaceMedium, Ui.medium), 18f * k, withAlpha(TUNGSTEN_CREAM, alpha), 0.01f, false);
                String t1 = ellipsize(line1, subPaint, maxW - 56f * k);
                float w1 = subPaint.measureText(t1);
                String t2 = "";
                float w2 = 0f;
                if (!line2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 11.5f * k, withAlpha(TUNGSTEN_MUTED, alpha), 0.10f, false);
                    t2 = ellipsize(line2.toUpperCase(Locale.ROOT), subPaint, maxW - 56f * k);
                    w2 = subPaint.measureText(t2);
                }
                float padX = 18f * k, padY = 12f * k, notchGap = 14f * k;
                float pW = Math.max(w1, w2) + 2 * padX + notchGap + 3f * k;
                float pH = (t2.isEmpty() ? 22f * k : 39f * k) + 2 * padY;
                float pL = rightSide ? (boxL + boxW - 74f * k - pW) : (boxL + 74f * k);
                float pT = boxT + boxH - 54f * k - pH;
                rectA.set(pL, pT, pL + pW, pT + pH);
                fillPaint.setShader(null);
                fillPaint.setColor(withAlpha(0xE2100F0D, alpha));
                c.drawRoundRect(rectA, 12f * k, 12f * k, fillPaint);
                strokePaint.setStrokeWidth(Math.max(1f, 1.1f * k));
                strokePaint.setColor(withAlpha(0x40FFC478, alpha));
                c.drawRoundRect(rectA, 12f * k, 12f * k, strokePaint);
                fillPaint.setColor(withAlpha(TUNGSTEN_AMBER, alpha));
                float nx = rightSide ? (pL + pW - padX - 3f * k) : (pL + padX);
                rectB.set(nx, pT + padY, nx + 3f * k, pT + pH - padY);
                c.drawRoundRect(rectB, 1.5f * k, 1.5f * k, fillPaint);
                resetText(subPaint, safeFace(Ui.spaceMedium, Ui.medium), 18f * k, withAlpha(TUNGSTEN_CREAM, alpha), 0.01f, false);
                c.drawText(t1, rightSide ? (nx - notchGap - w1) : (nx + 3f * k + notchGap), pT + padY + 16f * k, subPaint);
                if (!t2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 11.5f * k, withAlpha(TUNGSTEN_MUTED, alpha), 0.10f, false);
                    c.drawText(t2, rightSide ? (nx - notchGap - w2) : (nx + 3f * k + notchGap), pT + padY + 35f * k, subPaint);
                }
            } else if (STYLE_LIQUID_TOTEM.equals(style)) {
                // Architectural frosted glass bar with cool ice-blue accent tick matching Liquid Totem
                resetText(subPaint, safeFace(Ui.spaceMedium, Ui.medium), 18f * k, withAlpha(0xFAFFFFFF, alpha), 0.005f, false);
                String t1 = ellipsize(line1, subPaint, maxW - 56f * k);
                float w1 = subPaint.measureText(t1);
                String t2 = "";
                float w2 = 0f;
                if (!line2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.regular, Ui.medium), 13f * k, withAlpha(0xCCFFFFFF, alpha), 0.02f, false);
                    t2 = ellipsize(line2, subPaint, maxW - 56f * k);
                    w2 = subPaint.measureText(t2);
                }
                float padX = 18f * k, padY = 12f * k, barGap = 14f * k;
                float pW = Math.max(w1, w2) + 2 * padX + barGap + 2.5f * k;
                float pH = (t2.isEmpty() ? 22f * k : 39f * k) + 2 * padY;
                float pL = rightSide ? (boxL + boxW - 74f * k - pW) : (boxL + 74f * k);
                float pT = boxT + boxH - 56f * k - pH;
                rectA.set(pL, pT, pL + pW, pT + pH);
                int capTint = computeAdaptiveGlassTint(0x0C131E, 0.42f, 0.76f, st.lightCaption);
                drawGlassSurface(c, rectA, 16f * k, capTint, 0.56f, 8f * k, alpha, k, glassPainter);
                fillPaint.setShader(null);
                fillPaint.setColor(withAlpha(TOTEM_TICK, alpha));
                float bx = rightSide ? (pL + pW - padX - 2.5f * k) : (pL + padX);
                rectB.set(bx, pT + padY + 2f * k, bx + 2.5f * k, pT + pH - padY - 2f * k);
                c.drawRoundRect(rectB, 1.25f * k, 1.25f * k, fillPaint);
                resetText(subPaint, safeFace(Ui.spaceMedium, Ui.medium), 18f * k, withAlpha(0xFAFFFFFF, alpha), 0.005f, false);
                c.drawText(t1, rightSide ? (bx - barGap - w1) : (bx + 2.5f * k + barGap), pT + padY + 16f * k, subPaint);
                if (!t2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.regular, Ui.medium), 13f * k, withAlpha(0xCCFFFFFF, alpha), 0.02f, false);
                    c.drawText(t2, rightSide ? (bx - barGap - w2) : (bx + 2.5f * k + barGap), pT + padY + 35f * k, subPaint);
                }
            } else if (STYLE_BAUHAUS_DIAL.equals(style)) {
                // Swiss watchmaker minimal caption with signature vermilion jewel dot
                resetText(subPaint, safeFace(Ui.spaceMedium, Ui.medium), 19.5f * k, withAlpha(0xFCFFFFFF, alpha), 0.01f, false);
                String t1 = ellipsize(line1, subPaint, maxW - 24f * k);
                float w1 = subPaint.measureText(t1);
                String t2 = "";
                float w2 = 0f;
                if (!line2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 13f * k, withAlpha(0xD2FFFFFF, alpha), 0.14f, false);
                    t2 = ellipsize(line2.toUpperCase(Locale.ROOT), subPaint, maxW - 24f * k);
                    w2 = subPaint.measureText(t2);
                }
                float botY = boxT + boxH - 58f * k;
                float l1Y = t2.isEmpty() ? botY : (botY - 21f * k);
                float xAnchor = rightSide ? (boxL + boxW - 76f * k) : (boxL + 76f * k);
                fillPaint.setShader(null);
                fillPaint.setColor(withAlpha(BRAUN_VERMILION, alpha));
                float dotR = Math.max(3f, 4f * k);
                float dotX = rightSide ? (xAnchor - dotR) : (xAnchor + dotR);
                c.drawCircle(dotX, (l1Y + botY) * 0.5f - 6f * k, dotR, fillPaint);
                float gap = 18f * k;
                resetText(subPaint, safeFace(Ui.spaceMedium, Ui.medium), 19.5f * k, withAlpha(0xFCFFFFFF, alpha), 0.01f, false);
                applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                c.drawText(t1, rightSide ? (xAnchor - gap - w1) : (xAnchor + gap), l1Y, subPaint);
                if (!t2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 13f * k, withAlpha(0xD2FFFFFF, alpha), 0.14f, false);
                    applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                    c.drawText(t2, rightSide ? (xAnchor - gap - w2) : (xAnchor + gap), botY, subPaint);
                }
                subPaint.clearShadowLayer();
            } else if (STYLE_EDITORIAL_BOLD.equals(style)) {
                // Glossy magazine credit line (Playfair Display Italic + tracked uppercase artist)
                Typeface pItal = safeFace(Ui.playfairItalic, safeFace(Ui.serifItalic, Typeface.SERIF));
                resetText(subPaint, pItal, 27f * k, withAlpha(0xFFFFFDF8, alpha), 0.005f, false);
                String t1 = ellipsize(line1, subPaint, maxW);
                float w1 = subPaint.measureText(t1);
                String t2 = "";
                float w2 = 0f;
                if (!line2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 12.5f * k, withAlpha(0xD8FFFDF8, alpha), 0.20f, false);
                    t2 = ellipsize(line2.toUpperCase(Locale.ROOT), subPaint, maxW);
                    w2 = subPaint.measureText(t2);
                }
                float botY = boxT + boxH - 58f * k;
                float l1Y = t2.isEmpty() ? botY : (botY - 21f * k);
                float xAnchor = rightSide ? (boxL + boxW - 78f * k) : (boxL + 78f * k);
                resetText(subPaint, pItal, 27f * k, withAlpha(0xFFFFFDF8, alpha), 0.005f, false);
                applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                c.drawText(t1, rightSide ? (xAnchor - w1) : xAnchor, l1Y, subPaint);
                if (!t2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 12.5f * k, withAlpha(0xD8FFFDF8, alpha), 0.20f, false);
                    applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                    c.drawText(t2, rightSide ? (xAnchor - w2) : xAnchor, botY, subPaint);
                }
                subPaint.clearShadowLayer();
            } else if (STYLE_MONOGRAPH_SERIF.equals(style)) {
                // Authentic Museum Exhibition Placard with italic Cormorant title + warm ivory vertical rule + optical lift
                resetText(subPaint, safeFace(Ui.serifItalic, Typeface.SERIF), 31f * k, withAlpha(IVORY_PRIMARY, alpha), 0.005f, false);
                String t1 = ellipsize(line1, subPaint, maxW - 24f * k);
                float w1 = subPaint.measureText(t1);
                String t2 = "";
                float w2 = 0f;
                if (!line2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 13.5f * k, withAlpha(IVORY_MUTED, alpha), 0.20f, false);
                    t2 = ellipsize(line2.toUpperCase(Locale.ROOT), subPaint, maxW - 24f * k);
                    w2 = subPaint.measureText(t2);
                }
                float totalH = line2.isEmpty() ? 32f * k : 54f * k;
                float botY = boxT + boxH - 62f * k;
                float topY = botY - totalH;
                float margin = 84f * k;
                fillPaint.setShader(null);
                fillPaint.setColor(withAlpha(IVORY_RULE, alpha));
                if (rightSide) {
                    float barX = boxL + boxW - margin;
                    c.drawRect(barX - Math.max(2f, 2f * k), topY, barX, botY, fillPaint);
                    resetText(subPaint, safeFace(Ui.serifItalic, Typeface.SERIF), 31f * k, withAlpha(IVORY_PRIMARY, alpha), 0.005f, false);
                    applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                    c.drawText(t1, barX - 20f * k - w1, topY + 26f * k, subPaint);
                    if (!t2.isEmpty()) {
                        resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 13.5f * k, withAlpha(IVORY_MUTED, alpha), 0.20f, false);
                        applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                        c.drawText(t2, barX - 20f * k - w2, botY - 2f * k, subPaint);
                    }
                } else {
                    float barX = boxL + margin;
                    c.drawRect(barX, topY, barX + Math.max(2f, 2f * k), botY, fillPaint);
                    resetText(subPaint, safeFace(Ui.serifItalic, Typeface.SERIF), 31f * k, withAlpha(IVORY_PRIMARY, alpha), 0.005f, false);
                    applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                    c.drawText(t1, barX + 20f * k, topY + 26f * k, subPaint);
                    if (!t2.isEmpty()) {
                        resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 13.5f * k, withAlpha(IVORY_MUTED, alpha), 0.20f, false);
                        applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                        c.drawText(t2, barX + 20f * k, botY - 2f * k, subPaint);
                    }
                }
                subPaint.clearShadowLayer();
            } else if (STYLE_KINETIC_STACK.equals(style)) {
                // Swiss poster condensed uppercase title + short accent rule above + optical lift
                resetText(subPaint, safeFace(Ui.condensedSemiBold, Ui.displaySemibold), 28f * k, withAlpha(0xFCFFFFFF, alpha), 0.08f, false);
                String t1 = ellipsize(line1.toUpperCase(Locale.ROOT), subPaint, maxW);
                float w1 = subPaint.measureText(t1);
                String t2 = "";
                float w2 = 0f;
                if (!line2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 13.5f * k, withAlpha(0xD4FFFFFF, alpha), 0.16f, false);
                    t2 = ellipsize(line2.toUpperCase(Locale.ROOT), subPaint, maxW);
                    w2 = subPaint.measureText(t2);
                }
                float botY = boxT + boxH - 60f * k;
                float l1Y = line2.isEmpty() ? botY : (botY - 22f * k);
                float xAnchor = rightSide ? (boxL + boxW - 78f * k) : (boxL + 78f * k);
                fillPaint.setShader(null);
                fillPaint.setColor(withAlpha(0xF5FFFFFF, alpha));
                float ruleW = 30f * k;
                float ruleX = rightSide ? (xAnchor - ruleW) : xAnchor;
                c.drawRect(ruleX, l1Y - 35f * k, ruleX + ruleW, l1Y - 32.5f * k, fillPaint);

                resetText(subPaint, safeFace(Ui.condensedSemiBold, Ui.displaySemibold), 28f * k, withAlpha(0xFCFFFFFF, alpha), 0.08f, false);
                applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                c.drawText(t1, rightSide ? (xAnchor - w1) : xAnchor, l1Y, subPaint);
                if (!t2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.semibold, Ui.medium), 13.5f * k, withAlpha(0xD4FFFFFF, alpha), 0.16f, false);
                    applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                    c.drawText(t2, rightSide ? (xAnchor - w2) : xAnchor, botY, subPaint);
                }
                subPaint.clearShadowLayer();
            } else if (STYLE_ATELIER_OUTLINE.equals(style)) {
                // High-fashion editorial hairline horizontal rule + spaced Outfit uppercase + optical lift
                resetText(subPaint, safeFace(Ui.outfitSemiBold, Ui.outfitMedium), 18.5f * k, withAlpha(0xFCFFFFFF, alpha), 0.16f, false);
                String t1 = ellipsize(line1.toUpperCase(Locale.ROOT), subPaint, maxW);
                float w1 = subPaint.measureText(t1);
                String t2 = "";
                float w2 = 0f;
                if (!line2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.medium, Ui.regular), 14f * k, withAlpha(0xD2FFFFFF, alpha), 0.04f, false);
                    t2 = ellipsize(line2, subPaint, maxW);
                    w2 = subPaint.measureText(t2);
                }
                float botY = boxT + boxH - 60f * k;
                float l1Y = line2.isEmpty() ? botY : (botY - 22f * k);
                float xAnchor = rightSide ? (boxL + boxW - 78f * k) : (boxL + 78f * k);
                fillPaint.setShader(null);
                fillPaint.setColor(withAlpha(0xD6FFFFFF, alpha));
                float ruleW = 46f * k;
                float ruleX = rightSide ? (xAnchor - ruleW) : xAnchor;
                c.drawRect(ruleX, l1Y - 29f * k, ruleX + ruleW, l1Y - 27.5f * k, fillPaint);

                resetText(subPaint, safeFace(Ui.outfitSemiBold, Ui.outfitMedium), 18.5f * k, withAlpha(0xFCFFFFFF, alpha), 0.16f, false);
                applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                c.drawText(t1, rightSide ? (xAnchor - w1) : xAnchor, l1Y, subPaint);
                if (!t2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.medium, Ui.regular), 14f * k, withAlpha(0xD2FFFFFF, alpha), 0.04f, false);
                    applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                    c.drawText(t2, rightSide ? (xAnchor - w2) : xAnchor, botY, subPaint);
                }
                subPaint.clearShadowLayer();
            } else if (STYLE_SOLARI_FLAP.equals(style)) {
                // Solari anodized departure-board plaque
                resetText(subPaint, safeFace(Ui.oswaldMedium, Ui.condensedSemiBold), 19.5f * k, withAlpha(SOLARI_CREAM, alpha), 0.10f, false);
                String t1 = ellipsize(line1.toUpperCase(Locale.ROOT), subPaint, maxW - 36f * k);
                float w1 = subPaint.measureText(t1);
                String t2 = "";
                float w2 = 0f;
                if (!line2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 12f * k, withAlpha(SOLARI_MUTED, alpha), 0.08f, false);
                    t2 = ellipsize(line2.toUpperCase(Locale.ROOT), subPaint, maxW - 36f * k);
                    w2 = subPaint.measureText(t2);
                }
                float padX = 18f * k, padY = 11f * k;
                float pW = Math.max(w1, w2) + 2 * padX;
                float pH = (t2.isEmpty() ? 22f * k : 39f * k) + 2 * padY;
                float pL = rightSide ? (boxL + boxW - 74f * k - pW) : (boxL + 74f * k);
                float pT = boxT + boxH - 58f * k - pH;
                rectA.set(pL, pT, pL + pW, pT + pH);
                fillPaint.setShader(null);
                fillPaint.setColor(withAlpha(0xD6101319, alpha));
                c.drawRoundRect(rectA, 10f * k, 10f * k, fillPaint);
                strokePaint.setStrokeWidth(Math.max(1f, 1f * k));
                strokePaint.setColor(withAlpha(0x28FFFFFF, alpha));
                c.drawRoundRect(rectA, 10f * k, 10f * k, strokePaint);
                resetText(subPaint, safeFace(Ui.oswaldMedium, Ui.condensedSemiBold), 19.5f * k, withAlpha(SOLARI_CREAM, alpha), 0.10f, false);
                c.drawText(t1, rightSide ? (pL + pW - padX - w1) : (pL + padX), pT + padY + 17f * k, subPaint);
                if (!t2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 12f * k, withAlpha(SOLARI_MUTED, alpha), 0.08f, false);
                    c.drawText(t2, rightSide ? (pL + pW - padX - w2) : (pL + padX), pT + padY + 35f * k, subPaint);
                }
            } else if (STYLE_CHRONO_SWISS.equals(style)) {
                // Leica / Dieter Rams EXIF archive spec plate with vermilion "//" + optical lift
                resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 13f * k, withAlpha(BRAUN_VERMILION, alpha), 0.12f, false);
                String prefix = "//";
                float preW = subPaint.measureText(prefix) + 12f * k;
                resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 16f * k, withAlpha(0xFCFFFFFF, alpha), 0.10f, false);
                String t1 = ellipsize(line1.toUpperCase(Locale.ROOT), subPaint, maxW - preW);
                float w1 = subPaint.measureText(t1);
                String t2 = "";
                float w2 = 0f;
                if (!line2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.monoRegular, Typeface.MONOSPACE), 12.5f * k, withAlpha(0xCCFFFFFF, alpha), 0.10f, false);
                    t2 = ellipsize(line2.toUpperCase(Locale.ROOT), subPaint, maxW - preW);
                    w2 = subPaint.measureText(t2);
                }
                float botY = boxT + boxH - 58f * k;
                float l1Y = t2.isEmpty() ? botY : (botY - 20f * k);
                float xAnchor = rightSide ? (boxL + boxW - 78f * k) : (boxL + 78f * k);
                if (rightSide) {
                    resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 16f * k, withAlpha(0xFCFFFFFF, alpha), 0.10f, false);
                    applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                    c.drawText(t1, xAnchor - w1, l1Y, subPaint);
                    resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 13f * k, withAlpha(BRAUN_VERMILION, alpha), 0.12f, false);
                    applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                    c.drawText(prefix, xAnchor - w1 - preW, l1Y - 1f * k, subPaint);
                    if (!t2.isEmpty()) {
                        resetText(subPaint, safeFace(Ui.monoRegular, Typeface.MONOSPACE), 12.5f * k, withAlpha(0xCCFFFFFF, alpha), 0.10f, false);
                        applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                        c.drawText(t2, xAnchor - w2, botY, subPaint);
                    }
                } else {
                    resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 13f * k, withAlpha(BRAUN_VERMILION, alpha), 0.12f, false);
                    applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                    c.drawText(prefix, xAnchor, l1Y - 1f * k, subPaint);
                    resetText(subPaint, safeFace(Ui.monoMedium, Typeface.MONOSPACE), 16f * k, withAlpha(0xFCFFFFFF, alpha), 0.10f, false);
                    applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                    c.drawText(t1, xAnchor + preW, l1Y, subPaint);
                    if (!t2.isEmpty()) {
                        resetText(subPaint, safeFace(Ui.monoRegular, Typeface.MONOSPACE), 12.5f * k, withAlpha(0xCCFFFFFF, alpha), 0.10f, false);
                        applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                        c.drawText(t2, xAnchor + preW, botY, subPaint);
                    }
                }
                subPaint.clearShadowLayer();
            } else if (STYLE_WHISPER_AIR.equals(style)) {
                // Feather-light Kyoto zen whisper caption with crisp weight & optical lift
                resetText(subPaint, safeFace(Ui.regular, Ui.medium), 20.5f * k, withAlpha(0xFCFFFFFF, alpha), 0.02f, false);
                String t1 = ellipsize(line1, subPaint, maxW);
                float w1 = subPaint.measureText(t1);
                String t2 = "";
                float w2 = 0f;
                if (!line2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.regular, Ui.light), 14.5f * k, withAlpha(0xCCFFFFFF, alpha), 0.03f, false);
                    t2 = ellipsize(line2, subPaint, maxW);
                    w2 = subPaint.measureText(t2);
                }
                float botY = boxT + boxH - 58f * k;
                float l1Y = t2.isEmpty() ? botY : (botY - 22f * k);
                float xAnchor = rightSide ? (boxL + boxW - 80f * k) : (boxL + 80f * k);
                resetText(subPaint, safeFace(Ui.regular, Ui.medium), 20.5f * k, withAlpha(0xFCFFFFFF, alpha), 0.02f, false);
                applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                c.drawText(t1, rightSide ? (xAnchor - w1) : xAnchor, l1Y, subPaint);
                if (!t2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.regular, Ui.light), 14.5f * k, withAlpha(0xCCFFFFFF, alpha), 0.03f, false);
                    applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                    c.drawText(t2, rightSide ? (xAnchor - w2) : xAnchor, botY, subPaint);
                }
                subPaint.clearShadowLayer();
            } else {
                // Crystal Glass & Horizon Pill: crisp modern sans two-tier caption (+ translucent tick on Crystal Glass)
                boolean withTick = STYLE_CRYSTAL_GLASS.equals(style);
                float tickOffset = withTick ? 16f * k : 0f;
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 20f * k, withAlpha(0xFCFFFFFF, alpha), 0.005f, false);
                String t1 = ellipsize(line1, subPaint, maxW - tickOffset);
                float w1 = subPaint.measureText(t1);
                String t2 = "";
                float w2 = 0f;
                if (!line2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.regular, Ui.medium), 14.5f * k, withAlpha(0xCCFFFFFF, alpha), 0.02f, false);
                    t2 = ellipsize(line2, subPaint, maxW - tickOffset);
                    w2 = subPaint.measureText(t2);
                }
                float botY = boxT + boxH - (STYLE_HORIZON_PILL.equals(style) ? 64f * k : 58f * k);
                float l1Y = t2.isEmpty() ? botY : (botY - 22f * k);
                float xAnchor = rightSide ? (boxL + boxW - 72f * k) : (boxL + 72f * k);
                if (withTick) {
                    fillPaint.setShader(null);
                    fillPaint.setColor(withAlpha(0xCCFFFFFF, alpha));
                    float barTop = l1Y - 17f * k;
                    float barBot = botY + 2f * k;
                    float bx = rightSide ? (xAnchor - 2.5f * k) : xAnchor;
                    rectB.set(bx, barTop, bx + 2.5f * k, barBot);
                    c.drawRoundRect(rectB, 1.25f * k, 1.25f * k, fillPaint);
                }
                resetText(subPaint, safeFace(Ui.medium, Ui.regular), 20f * k, withAlpha(0xFCFFFFFF, alpha), 0.005f, false);
                applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                c.drawText(t1, rightSide ? (xAnchor - tickOffset - w1) : (xAnchor + tickOffset), l1Y, subPaint);
                if (!t2.isEmpty()) {
                    resetText(subPaint, safeFace(Ui.regular, Ui.medium), 14.5f * k, withAlpha(0xCCFFFFFF, alpha), 0.02f, false);
                    applyOpticalLift(subPaint, st.lightCaption, false, alpha, k);
                    c.drawText(t2, rightSide ? (xAnchor - tickOffset - w2) : (xAnchor + tickOffset), botY, subPaint);
                }
                subPaint.clearShadowLayer();
            }
        } finally {
            c.restore();
        }
    }

    // -------------------------------------------------------------------------
    // MARK: - Internal Horological Typography & Micro-Layout Helpers
    // -------------------------------------------------------------------------

    private static float alignedX(float blockLeft, float blockW, float itemW, int align) {
        if (align < 0) return blockLeft;
        if (align == 0) return blockLeft + (blockW - itemW) * 0.5f;
        return blockLeft + blockW - itemW;
    }

    /**
     * Draws {@code HH:MM} with an optically lifted, subtly dimmed/accented colon, optional tight optical lift
     * ({@code liftDemand >= 0}), and optional compact 12h AM/PM tag.
     */
    private float measureDimmedColonTimeWidth(
            TimeParts tp, Typeface tf, float sizePx, float letterSpacing,
            float colonTightenX, boolean tabular, float k) {
        resetText(textPaint, tf, sizePx, 0xFFFFFFFF, letterSpacing, tabular);
        int colonIdx = tp.digits.indexOf(':');
        if (colonIdx <= 0 || colonIdx >= tp.digits.length() - 1) {
            return textPaint.measureText(tp.digits);
        }
        String hh = tp.digits.substring(0, colonIdx);
        String mm = tp.digits.substring(colonIdx + 1);
        float wH = textPaint.measureText(hh);
        float wC = textPaint.measureText(":");
        float wM = textPaint.measureText(mm);
        float ampmW = 0f;
        if (!tp.ampm.isEmpty()) {
            resetText(subPaint, safeFace(Ui.medium, Ui.regular), Math.max(12f * k, sizePx * 0.16f),
                    0xFFFFFFFF, 0.08f, false);
            ampmW = 8f * k + subPaint.measureText(tp.ampm);
        }
        return wH + wC + 2 * colonTightenX + wM + ampmW;
    }

    private void drawDimmedColonTime(
            Canvas c, TimeParts tp, Typeface tf, float sizePx, float letterSpacing,
            float anchorX, float baselineY, int align,
            int digitColor, int colonColor, float colonLiftY, float colonTightenX,
            float liftDemand, float alpha, float k) {
        drawDimmedColonTime(c, tp, tf, sizePx, letterSpacing, anchorX, baselineY, align,
                digitColor, colonColor, colonLiftY, colonTightenX, liftDemand, alpha, k, true);
    }

    private void drawDimmedColonTime(
            Canvas c, TimeParts tp, Typeface tf, float sizePx, float letterSpacing,
            float anchorX, float baselineY, int align,
            int digitColor, int colonColor, float colonLiftY, float colonTightenX,
            float liftDemand, float alpha, float k, boolean tabular) {
        resetText(textPaint, tf, sizePx, digitColor, letterSpacing, tabular);
        if (liftDemand >= 0f) {
            applyOpticalLift(textPaint, liftDemand, true, alpha, k);
        }
        int colonIdx = tp.digits.indexOf(':');
        if (colonIdx <= 0 || colonIdx >= tp.digits.length() - 1) {
            float w = textPaint.measureText(tp.digits);
            float x = align < 0 ? anchorX : (align == 0 ? anchorX - w * 0.5f : anchorX - w);
            c.drawText(tp.digits, x, baselineY, textPaint);
            textPaint.clearShadowLayer();
            return;
        }
        String hh = tp.digits.substring(0, colonIdx);
        String mm = tp.digits.substring(colonIdx + 1);
        float wH = textPaint.measureText(hh);
        float wC = textPaint.measureText(":");
        float wM = textPaint.measureText(mm);
        float ampmW = 0f;
        if (!tp.ampm.isEmpty()) {
            resetText(subPaint, safeFace(Ui.medium, Ui.regular), Math.max(12f * k, sizePx * 0.16f),
                    withAlpha(digitColor, 0.78f), 0.08f, false);
            ampmW = 8f * k + subPaint.measureText(tp.ampm);
        }
        float totalW = wH + wC + 2 * colonTightenX + wM + ampmW;
        float x = align < 0 ? anchorX : (align == 0 ? anchorX - totalW * 0.5f : anchorX - totalW);

        textPaint.setColor(digitColor);
        c.drawText(hh, x, baselineY, textPaint);
        x += wH + colonTightenX;

        textPaint.setColor(colonColor);
        c.drawText(":", x, baselineY + colonLiftY, textPaint);
        x += wC + colonTightenX;

        textPaint.setColor(digitColor);
        c.drawText(mm, x, baselineY, textPaint);
        textPaint.clearShadowLayer();

        if (!tp.ampm.isEmpty()) {
            resetText(subPaint, safeFace(Ui.medium, Ui.regular), Math.max(12f * k, sizePx * 0.16f),
                    withAlpha(digitColor, 0.78f), 0.08f, false);
            if (liftDemand >= 0f) {
                applyOpticalLift(subPaint, liftDemand, false, alpha, k);
            }
            c.drawText(tp.ampm, x + wM + 8f * k, baselineY - sizePx * 0.44f, subPaint);
            subPaint.clearShadowLayer();
        }
    }

    private void drawLabeledRightValue(
            Canvas c, String label, String value, float rightEdge, float baselineY,
            float sizePx, int labelColor, int valueColor) {
        resetText(subPaint, safeFace(Ui.medium, Ui.regular), sizePx, valueColor, 0.04f, true);
        float vw = subPaint.measureText(value);
        c.drawText(value, rightEdge - vw, baselineY, subPaint);
        subPaint.setColor(labelColor);
        float lw = subPaint.measureText(label);
        c.drawText(label, rightEdge - vw - lw, baselineY, subPaint);
    }

    private float drawVerticalHairline(Canvas c, float x, float cy, float h, float totalGap, int color, float k) {
        float halfGap = totalGap * 0.5f;
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        c.drawRect(x + halfGap, cy - h * 0.5f, x + halfGap + Math.max(1f, 1f * k), cy + h * 0.5f, fillPaint);
        return x + totalGap;
    }

    private float drawZenDot(Canvas c, float x, float cy, float totalGap, int color, float k) {
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        c.drawCircle(x + totalGap * 0.5f, cy, Math.max(1.2f, 1.8f * k), fillPaint);
        return x + totalGap;
    }

    private String ellipsize(String text, Paint src, float maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 8f) return "";
        ellipsizePaint.set(src);
        return TextUtils.ellipsize(text, ellipsizePaint, maxWidth, TextUtils.TruncateAt.END).toString();
    }
}
