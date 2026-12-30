package io.soartv;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

/**
 * Headless JVM unit test suite for SoarTV native Phone Mirroring &amp; Casting
 * ({@link PhoneMirrorProtocol} and {@link PhoneMirrorManager}).
 *
 * <p><b>Why:</b> Guarantees wire-protocol integrity, frame-size safety caps, aspect-ratio stage
 * fitting for portrait/landscape phones on 4K &amp; 1080p TVs, strict MIME/extension upload
 * filtering, AirPlay receiver priority selection, and zero-emoji Quick Cast web page output.
 */
public final class PhoneMirrorTests {
    private static int passed;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("PhoneMirrorTests FAILED: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        testBinaryFrameRoundTripAndValidation();
        testMirrorStageRectAndQualityPresets();
        testEncodeDimensionsAndBoundedVideoQueue();
        testUploadMediaValidationAndConstantTimeEquals();
        testMirrorSessionStateAndAirPlaySelection();
        testQuickCastWebPageZeroEmojiAndActions();
        System.out.println("PhoneMirrorTests: " + passed + " assertions passed");
    }

    private static void testBinaryFrameRoundTripAndValidation() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        PhoneMirrorProtocol.writeJsonFrame(baos, PhoneMirrorProtocol.TYPE_HELLO, "{\"token\":\"tok_abc\"}", 10);
        PhoneMirrorProtocol.writeFrame(baos, new PhoneMirrorProtocol.Frame(
                PhoneMirrorProtocol.TYPE_VIDEO_CONFIG, PhoneMirrorProtocol.FLAG_CONFIG, 0, 20, new byte[]{0, 0, 0, 1, 103}));
        PhoneMirrorProtocol.writeFrame(baos, new PhoneMirrorProtocol.Frame(
                PhoneMirrorProtocol.TYPE_VIDEO_DATA, PhoneMirrorProtocol.FLAG_KEYFRAME, 1, 33, new byte[]{0, 0, 0, 1, 101, 42}));
        PhoneMirrorProtocol.writeFrame(baos, new PhoneMirrorProtocol.Frame(
                PhoneMirrorProtocol.TYPE_AUDIO_DATA, PhoneMirrorProtocol.FLAG_NONE, 0, 40, new byte[]{1, 2, 3, 4}));
        PhoneMirrorProtocol.writeJsonFrame(baos, PhoneMirrorProtocol.TYPE_ROTATION, "{\"width\":1920,\"height\":1080}", 50);
        PhoneMirrorProtocol.writeJsonFrame(baos, PhoneMirrorProtocol.TYPE_BYE, "{}", 60);

        ByteArrayInputStream bais = new ByteArrayInputStream(baos.toByteArray());
        PhoneMirrorProtocol.Frame f1 = PhoneMirrorProtocol.readFrame(bais);
        check(f1 != null && f1.type == PhoneMirrorProtocol.TYPE_HELLO, "Reads HELLO frame");
        check("{\"token\":\"tok_abc\"}".equals(f1.payloadUtf8()), "HELLO UTF-8 JSON preserved");

        PhoneMirrorProtocol.Frame f2 = PhoneMirrorProtocol.readFrame(bais);
        check(f2 != null && f2.type == PhoneMirrorProtocol.TYPE_VIDEO_CONFIG
                && (f2.flags & PhoneMirrorProtocol.FLAG_CONFIG) != 0 && f2.payload.length == 5,
                "Reads VIDEO_CONFIG frame with FLAG_CONFIG");

        PhoneMirrorProtocol.Frame f3 = PhoneMirrorProtocol.readFrame(bais);
        check(f3 != null && f3.type == PhoneMirrorProtocol.TYPE_VIDEO_DATA && f3.isKeyframe()
                && f3.extra == 1 && f3.timestampMs == 33 && f3.payload.length == 6,
                "Reads VIDEO_DATA keyframe with extra & timestamp");

        PhoneMirrorProtocol.Frame f4 = PhoneMirrorProtocol.readFrame(bais);
        check(f4 != null && f4.type == PhoneMirrorProtocol.TYPE_AUDIO_DATA && !f4.isKeyframe()
                && f4.payload.length == 4, "Reads AUDIO_DATA frame");

        PhoneMirrorProtocol.Frame f5 = PhoneMirrorProtocol.readFrame(bais);
        check(f5 != null && f5.type == PhoneMirrorProtocol.TYPE_ROTATION
                && f5.payloadUtf8().contains("1920"), "Reads ROTATION JSON frame");

        PhoneMirrorProtocol.Frame f6 = PhoneMirrorProtocol.readFrame(bais);
        check(f6 != null && f6.type == PhoneMirrorProtocol.TYPE_BYE, "Reads BYE frame");
        check(PhoneMirrorProtocol.readFrame(bais) == null, "Clean EOF returns null");

        // Invalid magic rejected
        boolean badMagicThrew = false;
        try {
            PhoneMirrorProtocol.readFrame(new ByteArrayInputStream(
                    "NOPE012345678901".getBytes(StandardCharsets.US_ASCII)));
        } catch (IOException expected) {
            badMagicThrew = true;
        }
        check(badMagicThrew, "Rejects frame with invalid magic header");

        // Oversized payload rejected on write
        boolean oversizedWriteThrew = false;
        try {
            byte[] huge = new byte[PhoneMirrorProtocol.MAX_FRAME_PAYLOAD_BYTES + 1];
            PhoneMirrorProtocol.writeFrame(new ByteArrayOutputStream(),
                    new PhoneMirrorProtocol.Frame(PhoneMirrorProtocol.TYPE_VIDEO_DATA, 0, 0, 0, huge));
        } catch (IOException expected) {
            oversizedWriteThrew = true;
        }
        check(oversizedWriteThrew, "Rejects oversized frame payload on write");
    }

    private static void testMirrorStageRectAndQualityPresets() {
        // Portrait phone (1080x2340) centered vertically on 4K TV (3840x2160)
        PhoneMirrorProtocol.StageRect portrait4k =
                PhoneMirrorProtocol.computeMirrorStageRect(3840, 2160, 1080, 2340);
        check(!portrait4k.landscape, "Portrait phone marked landscape=false");
        check(portrait4k.height == 2160 && portrait4k.top == 0, "Portrait fills 4K vertical height");
        check(portrait4k.width == 997 && portrait4k.left == (3840 - 997) / 2,
                "Portrait preserves aspect ratio centered horizontally on 4K TV");

        // Landscape phone (2340x1080) fits 1080p TV width edge-to-edge without cropping
        PhoneMirrorProtocol.StageRect landscape1080 =
                PhoneMirrorProtocol.computeMirrorStageRect(1920, 1080, 2340, 1080);
        check(landscape1080.landscape, "Landscape phone marked landscape=true");
        check(landscape1080.width == 1920 && landscape1080.left == 0, "Wide landscape fills TV width");
        check(landscape1080.height == 886 && landscape1080.top == (1080 - 886) / 2,
                "Wide landscape letterboxed symmetrically without cropping");

        // Exact 16:9 landscape fills 100% edge-to-edge
        PhoneMirrorProtocol.StageRect exact16x9 =
                PhoneMirrorProtocol.computeMirrorStageRect(3840, 2160, 1920, 1080);
        check(exact16x9.left == 0 && exact16x9.top == 0 && exact16x9.width == 3840 && exact16x9.height == 2160,
                "16:9 landscape expands edge-to-edge on 4K TV");

        // Quality presets
        check("1080p".equals(PhoneMirrorProtocol.resolveQualityPreset("auto").id), "auto -> 1080p60");
        check(PhoneMirrorProtocol.resolveQualityPreset("1080p").fps == 60, "1080p runs at 60fps");
        check(PhoneMirrorProtocol.resolveQualityPreset("1080p").bitrateBps == 5_500_000, "1080p uses steady Wi-Fi-safe 5.5 Mbps bitrate");
        check("720p".equals(PhoneMirrorProtocol.resolveQualityPreset("balanced").id), "balanced -> 720p60");
        check("smooth".equals(PhoneMirrorProtocol.resolveQualityPreset("30fps").id), "30fps -> smooth");
    }

    private static void testEncodeDimensionsAndBoundedVideoQueue() throws Exception {
        // Samsung Galaxy S23 portrait (1080x2340 @ 450dpi) -> exact 4K vertical height 2160 with scaled DPI
        PhoneMirrorProtocol.EncodeSpec s23Portrait = PhoneMirrorProtocol.computeEncodeDimensions(
                1080, 2340, 450, PhoneMirrorProtocol.PRESET_1080P60, 8);
        check(s23Portrait.height == 2160 && s23Portrait.width == 992,
                "Portrait S23 caps cleanly at 992x2160 (got " + s23Portrait.width + "x" + s23Portrait.height + ")");
        check(s23Portrait.dpi < 450 && s23Portrait.dpi >= 400,
                "Portrait VirtualDisplay DPI scales proportionally (got " + s23Portrait.dpi + ")");

        // Samsung Galaxy S23 landscape (2340x1080 @ 450dpi) -> near-1:1 native 2336x1080
        PhoneMirrorProtocol.EncodeSpec s23Landscape = PhoneMirrorProtocol.computeEncodeDimensions(
                2340, 1080, 450, PhoneMirrorProtocol.PRESET_1080P60, 8);
        check(s23Landscape.width == 2336 && s23Landscape.height == 1080,
                "Landscape S23 keeps crisp native 2336x1080 (got " + s23Landscape.width + "x" + s23Landscape.height + ")");
        check(s23Landscape.height <= 2160, "Landscape height stays within 4K TV decoder bounds");

        // 720p preset downscales cleanly with proportional DPI
        PhoneMirrorProtocol.EncodeSpec p720 = PhoneMirrorProtocol.computeEncodeDimensions(
                1080, 2340, 450, PhoneMirrorProtocol.PRESET_720P60, 8);
        check(p720.width <= 720 && p720.height <= 1600 && (p720.width % 8 == 0) && (p720.height % 8 == 0),
                "720p preset fits 720x1600 aligned to 8 (got " + p720.width + "x" + p720.height + ")");
        check(p720.dpi < 320, "720p DPI scales down proportionally");

        // BoundedVideoQueue: GOP-safe overflow! Never drops VIDEO_CONFIG, never drops a mid-GOP
        // P-frame while forwarding broken later P-frames, and recovers cleanly on the next IDR.
        PhoneMirrorProtocol.BoundedVideoQueue q = new PhoneMirrorProtocol.BoundedVideoQueue(3);
        PhoneMirrorProtocol.Frame cfg = new PhoneMirrorProtocol.Frame(PhoneMirrorProtocol.TYPE_VIDEO_CONFIG, 0, 0, 1, new byte[]{1});
        PhoneMirrorProtocol.Frame key1 = new PhoneMirrorProtocol.Frame(PhoneMirrorProtocol.TYPE_VIDEO_DATA, PhoneMirrorProtocol.FLAG_KEYFRAME, 0, 2, new byte[]{2});
        PhoneMirrorProtocol.Frame p1 = new PhoneMirrorProtocol.Frame(PhoneMirrorProtocol.TYPE_VIDEO_DATA, 0, 0, 3, new byte[]{3});
        PhoneMirrorProtocol.Frame p2 = new PhoneMirrorProtocol.Frame(PhoneMirrorProtocol.TYPE_VIDEO_DATA, 0, 0, 4, new byte[]{4});
        PhoneMirrorProtocol.Frame p3 = new PhoneMirrorProtocol.Frame(PhoneMirrorProtocol.TYPE_VIDEO_DATA, 0, 0, 5, new byte[]{5});
        PhoneMirrorProtocol.Frame p4 = new PhoneMirrorProtocol.Frame(PhoneMirrorProtocol.TYPE_VIDEO_DATA, 0, 0, 6, new byte[]{6});
        PhoneMirrorProtocol.Frame key2 = new PhoneMirrorProtocol.Frame(PhoneMirrorProtocol.TYPE_VIDEO_DATA, PhoneMirrorProtocol.FLAG_KEYFRAME, 0, 7, new byte[]{7});

        check(!q.offer(cfg), "Config frame enqueued without drops");
        check(!q.offer(key1), "First keyframe enqueued");
        check(!q.offer(p1), "P1 enqueued");
        check(!q.offer(p2), "P2 enqueued (at capacity 3)");
        check(q.offer(p3), "Overflow triggers GOP-safe flush + awaitingKeyframe");
        check(q.isAwaitingKeyframe(), "Queue enters awaitingKeyframe on overflow");
        check(q.droppedCount() == 4L, "Overflow cleared 3 stale data frames + dropped triggering P3");
        check(q.offer(p4), "Orphaned P4 dropped cleanly while awaitingKeyframe");
        check(q.droppedCount() == 5L, "Orphaned P4 counted in droppedFrames");
        check(!q.offer(key2), "Fresh IDR keyframe exits awaitingKeyframe cleanly");
        check(!q.isAwaitingKeyframe(), "awaitingKeyframe cleared on fresh IDR");
        PhoneMirrorProtocol.Frame out1 = q.take(100L);
        PhoneMirrorProtocol.Frame out2 = q.take(100L);
        check(out1 != null && out1.type == PhoneMirrorProtocol.TYPE_VIDEO_CONFIG, "Config frame preserved ahead of keyframe");
        check(out2 != null && out2.timestampMs == 7 && out2.isKeyframe(), "Fresh keyframe delivered immediately");
    }

    private static void testUploadMediaValidationAndConstantTimeEquals() {
        check("photo".equals(PhoneMirrorProtocol.resolveCastMediaKind("image/jpeg", "IMG_001.JPG")),
                "Accepts JPEG photo");
        check("photo".equals(PhoneMirrorProtocol.resolveCastMediaKind("image/heic; charset=binary", "pic.heic")),
                "Accepts iPhone HEIC photo");
        check("photo".equals(PhoneMirrorProtocol.resolveCastMediaKind("application/octet-stream", "shot.webp")),
                "Accepts WebP by filename fallback");
        check("video".equals(PhoneMirrorProtocol.resolveCastMediaKind("video/quicktime", "clip.mov")),
                "Accepts iPhone MOV video");
        check("video".equals(PhoneMirrorProtocol.resolveCastMediaKind("", "holiday.mp4")),
                "Accepts MP4 by filename fallback");

        // Arbitrary executables / web payloads strictly rejected
        check("".equals(PhoneMirrorProtocol.resolveCastMediaKind("application/vnd.android.package-archive", "app.apk")),
                "Rejects APK uploads");
        check("".equals(PhoneMirrorProtocol.resolveCastMediaKind("text/html", "xss.html")),
                "Rejects HTML uploads");
        check("".equals(PhoneMirrorProtocol.resolveCastMediaKind("application/javascript", "evil.js")),
                "Rejects JS uploads");
        check("".equals(PhoneMirrorProtocol.resolveCastMediaKind("application/x-msdownload", "run.exe")),
                "Rejects EXE uploads");

        check(PhoneMirrorProtocol.maxUploadBytesForKind("photo") == PhoneMirrorProtocol.MAX_PHOTO_UPLOAD_BYTES,
                "Photo max upload size cap");
        check(PhoneMirrorProtocol.maxUploadBytesForKind("video") == PhoneMirrorProtocol.MAX_VIDEO_UPLOAD_BYTES,
                "Video max upload size cap");
        check(PhoneMirrorProtocol.maxUploadBytesForKind("other") == 0L, "Unknown kind cap is 0");

        check(".heic".equals(PhoneMirrorProtocol.safeExtensionForUpload("photo", "image/heic", "a.HEIC")),
                "Safe .heic extension");
        check(".mov".equals(PhoneMirrorProtocol.safeExtensionForUpload("video", "video/quicktime", "b.mov")),
                "Safe .mov extension");

        check(PhoneMirrorProtocol.constantTimeEquals("secret-token-123", "secret-token-123"),
                "constantTimeEquals accepts identical tokens");
        check(!PhoneMirrorProtocol.constantTimeEquals("secret-token-123", "secret-token-124"),
                "constantTimeEquals rejects mismatched token");
        check(!PhoneMirrorProtocol.constantTimeEquals("", ""),
                "constantTimeEquals rejects empty tokens");
        check(!PhoneMirrorProtocol.constantTimeEquals("abc", null),
                "constantTimeEquals rejects null");
    }

    private static void testMirrorSessionStateAndAirPlaySelection() {
        PhoneMirrorManager.MirrorSessionState state = new PhoneMirrorManager.MirrorSessionState(
                true, PhoneMirrorManager.MODE_SCREEN, "tok_xyz", "Pixel 9", "android",
                "1080p", true, 1080, 2400, "", "", 1700000123L);
        String json = state.toJsonString();
        PhoneMirrorManager.MirrorSessionState parsed = PhoneMirrorManager.MirrorSessionState.fromJsonString(json);
        check(parsed.active && PhoneMirrorManager.MODE_SCREEN.equals(parsed.mode), "State mode round-trips");
        check("tok_xyz".equals(parsed.sessionToken) && "Pixel 9".equals(parsed.deviceName),
                "State token and deviceName round-trip");
        check(parsed.audioEnabled && parsed.videoWidth == 1080 && parsed.videoHeight == 2400,
                "State audio & resolution round-trip");
        check(parsed.updatedAtMs == 1700000123L, "State timestamp round-trips");
        check(!PhoneMirrorManager.MirrorSessionState.fromJsonString("").active, "Empty JSON defaults to idle");

        // AirPlay receiver priority: built-in OEM > free open-source > third-party > none
        PhoneMirrorManager.ReceiverAppInfo sonyWins = PhoneMirrorManager.selectBestAirPlayReceiver(
                Arrays.asList("com.ionitech.airscreen", "com.uxplay.android", "com.sony.dtv.airplayapp"));
        check(sonyWins != null && "com.sony.dtv.airplayapp".equals(sonyWins.packageName) && sonyWins.builtIn,
                "Built-in Sony AirPlay takes priority over third-party apps");

        PhoneMirrorManager.ReceiverAppInfo uxPlayWins = PhoneMirrorManager.selectBestAirPlayReceiver(
                Arrays.asList("com.ionitech.airscreen", "com.uxplay.android"));
        check(uxPlayWins != null && "com.uxplay.android".equals(uxPlayWins.packageName),
                "Free UxPlay AirPlay takes priority over paid AirScreen");

        PhoneMirrorManager.ReceiverAppInfo airScreenFallback = PhoneMirrorManager.selectBestAirPlayReceiver(
                Collections.singletonList("com.ionitech.airscreen"));
        check(airScreenFallback != null && "AirScreen".equals(airScreenFallback.displayName),
                "Falls back cleanly to AirScreen when only AirScreen is installed");

        PhoneMirrorManager.ReceiverAppInfo miracastOnly = PhoneMirrorManager.selectBestAirPlayReceiver(
                Collections.singletonList("com.mediatek.miracast"));
        check(miracastOnly == null, "Miracast-only receiver is not misreported as AirPlay");
    }

    private static void testQuickCastWebPageZeroEmojiAndActions() {
        String htmlWithAirPlay = PhoneMirrorManager.buildQuickCastWebPageHtml(
                "Living Room TV", "http://192.168.1.23:8484", "AirPlay Receiver", true, "qt_123");
        check(htmlWithAirPlay.contains("Cast to Living Room TV"), "Quick Cast HTML shows TV name");
        check(htmlWithAirPlay.contains("/api/mirror/upload"), "Quick Cast HTML wires upload endpoint");
        check(htmlWithAirPlay.contains("Activate AirPlay on TV"), "Quick Cast HTML includes AirPlay wake button");
        check(htmlWithAirPlay.contains("/SoarTV-Remote.apk"), "Quick Cast HTML links Android Remote APK");

        String htmlNoAirPlay = PhoneMirrorManager.buildQuickCastWebPageHtml(
                "Bedroom TV", "http://192.168.1.19:8484", "", false, "qt_456");
        check(!htmlNoAirPlay.contains("Activate AirPlay on TV"),
                "Quick Cast HTML hides AirPlay wake button when no AirPlay app is installed");
        check(htmlNoAirPlay.contains("Camera Roll"), "Quick Cast HTML still offers Camera Roll casting");

        // Zero-emoji invariant across generated HTML
        for (int i = 0; i < htmlWithAirPlay.length(); ) {
            int cp = htmlWithAirPlay.codePointAt(i);
            check(!(cp >= 0x1F300 && cp <= 0x1FAFF), "Quick Cast HTML must contain zero emojis");
            i += Character.charCount(cp);
        }
    }
}
