package io.soartv;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.view.Display;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Zero-PC TV screenshot capture engine serving {@code GET /api/screenshot} for the Companion Remote.
 *
 * <p><b>Why:</b> Lets users capture what is on their TV screen (Stremio shows, YouTube, PC games, SoarTV UI, 4K art)
 * directly to their phone gallery with a single tap while transparently flagging Widevine L1 DRM apps whose hardware
 * video layer Android blanks for security.
 *
 * <p><b>What:</b>
 * <ol>
 *   <li><b>Primary (Android 11+ / API 30+, Zero ADB):</b> Sends a non-exported package-scoped broadcast to
 *       {@link RemoteKeyService} ({@code :keys}), which calls {@link AccessibilityService#takeScreenshot} and saves a
 *       scaled {@code <= 1920x1080} PNG to {@code cacheDir/last_screenshot.png}.</li>
 *   <li><b>Fallback (Android 8–10 or when Accessibility screenshot is unavailable):</b> Captures PNG bytes via
 *       Zero-PC loopback {@link Adb#shellBytes(String)} running {@code screencap -p}.</li>
 * </ol>
 */
public final class TvScreenCapture {

    public static final String ACTION_TAKE_SCREENSHOT = "io.soartv.ACTION_TAKE_SCREENSHOT";
    public static final String EXTRA_REQ_ID = "reqId";
    public static final String SCREENSHOT_FILENAME = "last_screenshot.png";
    public static final String STAMP_FILENAME = "last_screenshot.stamp";
    public static final int MAX_OUT_WIDTH = 1920;
    public static final int MAX_OUT_HEIGHT = 1080;
    private static final long A11Y_WAIT_TIMEOUT_MS = 2_800L;
    private static final long COOLDOWN_MS = 1_200L;

    private static volatile long lastCaptureAtMs = 0L;
    private static volatile byte[] lastCachedPng = null;
    private static volatile String lastCachedMethod = "";

    private static final Executor A11Y_SHOT_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "soartv-a11y-shot");
        t.setDaemon(true);
        return t;
    });

    private TvScreenCapture() {}

    /** Result returned to {@link RemoteControlServer} for {@code GET /api/screenshot}. */
    public static final class CaptureResult {
        public final boolean ok;
        public final byte[] pngBytes;
        public final String method; // "accessibility", "adb_screencap", "cached", "failed"
        public final boolean drmWarning;
        public final String error;

        public CaptureResult(boolean ok, byte[] pngBytes, String method, boolean drmWarning, String error) {
            this.ok = ok;
            this.pngBytes = pngBytes != null ? pngBytes : new byte[0];
            this.method = method != null ? method : "failed";
            this.drmWarning = drmWarning;
            this.error = error != null ? error : "";
        }
    }

    /** Pure helper: returns {@code true} if {@code bytes} begins with the standard 8-byte PNG signature. */
    public static boolean isValidPngSignature(byte[] bytes) {
        if (bytes == null || bytes.length < 8) return false;
        return (bytes[0] & 0xFF) == 0x89
                && bytes[1] == 0x50
                && bytes[2] == 0x4E
                && bytes[3] == 0x47
                && bytes[4] == 0x0D
                && bytes[5] == 0x0A
                && bytes[6] == 0x1A
                && bytes[7] == 0x0A;
    }

    /** Pure helper: computes downscaled dimensions fitting inside {@code maxW x maxH} preserving aspect ratio. */
    public static int[] computeScaledDimensions(int srcW, int srcH, int maxW, int maxH) {
        if (srcW <= 0 || srcH <= 0) return new int[]{0, 0};
        if (srcW <= maxW && srcH <= maxH) return new int[]{srcW, srcH};
        float scale = Math.min((float) maxW / srcW, (float) maxH / srcH);
        int outW = Math.max(1, Math.round(srcW * scale));
        int outH = Math.max(1, Math.round(srcH * scale));
        return new int[]{outW, outH};
    }

    /**
     * Captures the current TV screen synchronously (call on worker thread, never on UI thread).
     */
    public static synchronized CaptureResult captureSync(Context context, boolean drmAppActive) {
        if (context == null) {
            return new CaptureResult(false, null, "failed", drmAppActive, "no_context");
        }
        long now = System.currentTimeMillis();
        if (lastCachedPng != null && lastCachedPng.length > 0 && (now - lastCaptureAtMs) < COOLDOWN_MS) {
            return new CaptureResult(true, lastCachedPng, lastCachedMethod.isEmpty() ? "cached" : lastCachedMethod,
                    drmAppActive, "");
        }

        // 1. Primary path (Android 11+ / API 30+): AccessibilityService.takeScreenshot via :keys
        if (Build.VERSION.SDK_INT >= 30) {
            byte[] a11yPng = requestAccessibilityScreenshotSync(context);
            if (isValidPngSignature(a11yPng)) {
                lastCaptureAtMs = System.currentTimeMillis();
                lastCachedPng = a11yPng;
                lastCachedMethod = "accessibility";
                return new CaptureResult(true, a11yPng, "accessibility", drmAppActive, "");
            }
        }

        // 2. Universal fallback (Android 8-14): Zero-PC loopback ADB `screencap -p`
        byte[] adbPng = captureViaLoopbackAdbSync(context);
        if (isValidPngSignature(adbPng)) {
            byte[] optimized = downscalePngIfOversized(adbPng);
            lastCaptureAtMs = System.currentTimeMillis();
            lastCachedPng = optimized;
            lastCachedMethod = "adb_screencap";
            return new CaptureResult(true, optimized, "adb_screencap", drmAppActive, "");
        }

        return new CaptureResult(
                false,
                null,
                "failed",
                drmAppActive,
                "Could not capture TV screen (Accessibility screenshot & loopback ADB unavailable)"
        );
    }

    /**
     * Invoked inside {@link RemoteKeyService} ({@code :keys}) on receiving {@link #ACTION_TAKE_SCREENSHOT}.
     */
    public static void handleAccessibilityCaptureRequest(AccessibilityService service, String reqId) {
        if (service == null || reqId == null || reqId.isEmpty() || Build.VERSION.SDK_INT < 30) return;
        final File cacheDir = service.getApplicationContext().getCacheDir();
        try {
            service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    A11Y_SHOT_EXECUTOR,
                    new AccessibilityService.TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(AccessibilityService.ScreenshotResult result) {
                            Bitmap hw = null;
                            Bitmap sw = null;
                            Bitmap scaled = null;
                            try (HardwareBuffer buf = result.getHardwareBuffer()) {
                                hw = Bitmap.wrapHardwareBuffer(buf, result.getColorSpace());
                                if (hw == null) {
                                    writeStamp(cacheDir, reqId + ":ERR");
                                    return;
                                }
                                sw = hw.copy(Bitmap.Config.ARGB_8888, false);
                                if (sw == null) {
                                    writeStamp(cacheDir, reqId + ":ERR");
                                    return;
                                }
                                int[] dims = computeScaledDimensions(
                                        sw.getWidth(), sw.getHeight(), MAX_OUT_WIDTH, MAX_OUT_HEIGHT);
                                Bitmap target = sw;
                                if (dims[0] > 0 && dims[1] > 0 && (dims[0] != sw.getWidth() || dims[1] != sw.getHeight())) {
                                    scaled = Bitmap.createScaledBitmap(sw, dims[0], dims[1], true);
                                    target = scaled;
                                }
                                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                                target.compress(Bitmap.CompressFormat.PNG, 92, bos);
                                writeBytesAtomic(new File(cacheDir, SCREENSHOT_FILENAME), bos.toByteArray());
                                writeStamp(cacheDir, reqId + ":OK");
                            } catch (Throwable t) {
                                AppLog.w("TvScreenCapture: accessibility capture processing failed", t);
                                writeStamp(cacheDir, reqId + ":ERR");
                            } finally {
                                if (scaled != null && !scaled.isRecycled()) scaled.recycle();
                                if (sw != null && !sw.isRecycled()) sw.recycle();
                                if (hw != null && !hw.isRecycled()) hw.recycle();
                            }
                        }

                        @Override
                        public void onFailure(int errorCode) {
                            writeStamp(cacheDir, reqId + ":ERR:" + errorCode);
                        }
                    }
            );
        } catch (Throwable t) {
            AppLog.w("TvScreenCapture: takeScreenshot threw", t);
            writeStamp(cacheDir, reqId + ":ERR");
        }
    }

    private static byte[] requestAccessibilityScreenshotSync(Context context) {
        File cacheDir = context.getCacheDir();
        String reqId = "shot_" + System.currentTimeMillis();
        try {
            Intent intent = new Intent(ACTION_TAKE_SCREENSHOT);
            intent.setPackage(context.getPackageName());
            intent.putExtra(EXTRA_REQ_ID, reqId);
            context.sendBroadcast(intent);
        } catch (Throwable ignored) {
            return null;
        }

        long deadline = System.currentTimeMillis() + A11Y_WAIT_TIMEOUT_MS;
        File stampFile = new File(cacheDir, STAMP_FILENAME);
        while (System.currentTimeMillis() < deadline) {
            String stamp = readTextQuiet(stampFile);
            if (stamp.startsWith(reqId + ":OK")) {
                return readBytesQuiet(new File(cacheDir, SCREENSHOT_FILENAME));
            }
            if (stamp.startsWith(reqId + ":ERR")) {
                return null;
            }
            try {
                Thread.sleep(60L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    private static byte[] captureViaLoopbackAdbSync(Context context) {
        try (Adb adb = Adb.connectSignedOnly(context)) {
            if (adb == null) return null;
            return adb.execBytes("screencap -p");
        } catch (Throwable t) {
            AppLog.w("TvScreenCapture: loopback ADB screencap failed: " + t.getMessage());
            return null;
        }
    }

    private static byte[] downscalePngIfOversized(byte[] rawPng) {
        if (rawPng == null || rawPng.length < 1_800_000) return rawPng;
        Bitmap decoded = null;
        Bitmap scaled = null;
        try {
            decoded = BitmapFactory.decodeByteArray(rawPng, 0, rawPng.length);
            if (decoded == null) return rawPng;
            int[] dims = computeScaledDimensions(decoded.getWidth(), decoded.getHeight(), MAX_OUT_WIDTH, MAX_OUT_HEIGHT);
            if (dims[0] == decoded.getWidth() && dims[1] == decoded.getHeight()) return rawPng;
            scaled = Bitmap.createScaledBitmap(decoded, dims[0], dims[1], true);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.PNG, 90, bos);
            return bos.toByteArray();
        } catch (Throwable ignored) {
            return rawPng;
        } finally {
            if (scaled != null && !scaled.isRecycled()) scaled.recycle();
            if (decoded != null && !decoded.isRecycled()) decoded.recycle();
        }
    }

    private static void writeStamp(File dir, String val) {
        writeBytesAtomic(new File(dir, STAMP_FILENAME), val.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytesAtomic(File target, byte[] bytes) {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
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
        } catch (Throwable ignored) {
        }
    }

    private static byte[] readBytesQuiet(File f) {
        if (f == null || !f.exists() || f.length() <= 0 || f.length() > 16 * 1024 * 1024) return null;
        try (FileInputStream fis = new FileInputStream(f); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String readTextQuiet(File f) {
        byte[] b = readBytesQuiet(f);
        return b != null ? new String(b, StandardCharsets.UTF_8).trim() : "";
    }
}
