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
        testUdpFragmentationReassemblyAndPtsPacer();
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
        check(PhoneMirrorProtocol.resolveQualityPreset("1080p").bitrateBps == 6_500_000, "1080p uses Wi-Fi-safe 6.5 Mbps motion bitrate");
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

    private static void testUdpFragmentationReassemblyAndPtsPacer() {
        int sid = PhoneMirrorProtocol.deriveSessionId("tok_live_session_99");
        check(sid != 0, "Session ID derived non-zero");
        check(sid == PhoneMirrorProtocol.deriveSessionId("tok_live_session_99"), "Session ID deterministic");

        // Multi-fragment IDR keyframe (4,500 bytes -> 4 MTU-safe UDP datagrams)
        byte[] keyPayload = new byte[4500];
        for (int i = 0; i < keyPayload.length; i++) keyPayload[i] = (byte) ((i * 31) & 0xFF);
        byte[][] keyFrags = PhoneMirrorProtocol.fragmentUdpFrame(
                sid, PhoneMirrorProtocol.TYPE_VIDEO_DATA, PhoneMirrorProtocol.FLAG_KEYFRAME, 1, 100, keyPayload, keyPayload.length);
        check(keyFrags != null && keyFrags.length == 4, "4500B keyframe splits into 4 MTU-safe fragments");
        for (byte[] frag : keyFrags) {
            check(frag.length <= PhoneMirrorProtocol.UDP_HEADER_BYTES + PhoneMirrorProtocol.UDP_MAX_FRAG_PAYLOAD,
                    "Every UDP fragment stays strictly below 1500B MTU");
        }

        // Reassemble out-of-order + duplicate fragment + reject wrong sessionId
        PhoneMirrorProtocol.UdpFrameReassembler reasm = new PhoneMirrorProtocol.UdpFrameReassembler(sid);
        byte[][] wrongSidFrags = PhoneMirrorProtocol.fragmentUdpFrame(
                sid + 1, PhoneMirrorProtocol.TYPE_VIDEO_DATA, PhoneMirrorProtocol.FLAG_KEYFRAME, 1, 100, keyPayload, keyPayload.length);
        check(reasm.ingest(wrongSidFrags[0], wrongSidFrags[0].length).frame == null, "Wrong sessionId rejected");

        check(reasm.ingest(keyFrags[2], keyFrags[2].length).frame == null, "Out-of-order frag 2 buffered");
        check(reasm.ingest(keyFrags[0], keyFrags[0].length).frame == null, "Out-of-order frag 0 buffered");
        check(reasm.ingest(keyFrags[2], keyFrags[2].length).frame == null, "Duplicate frag 2 ignored cleanly");
        check(reasm.ingest(keyFrags[3], keyFrags[3].length).frame == null, "Frag 3 buffered");
        PhoneMirrorProtocol.UdpIngestResult keyRes = reasm.ingest(keyFrags[1], keyFrags[1].length);
        check(keyRes.frame != null && !keyRes.requestIdr && keyRes.frame.isKeyframe()
                && Arrays.equals(keyRes.frame.payload, keyPayload),
                "Out-of-order keyframe reassembled byte-for-byte");

        // Contiguous P-frame #2 arrives cleanly
        byte[] p2Payload = new byte[]{10, 20, 30, 40, 50};
        byte[][] p2Frags = PhoneMirrorProtocol.fragmentUdpFrame(
                sid, PhoneMirrorProtocol.TYPE_VIDEO_DATA, PhoneMirrorProtocol.FLAG_NONE, 2, 117, p2Payload, p2Payload.length);
        PhoneMirrorProtocol.UdpIngestResult p2Res = reasm.ingest(p2Frags[0], p2Frags[0].length);
        check(p2Res.frame != null && !p2Res.requestIdr && Arrays.equals(p2Res.frame.payload, p2Payload),
                "Contiguous P-frame #2 delivered immediately");

        // Simulate P-frame #3 lost -> P-frame #4 triggers instant requestIdr without feeding broken P4!
        byte[][] p4Frags = PhoneMirrorProtocol.fragmentUdpFrame(
                sid, PhoneMirrorProtocol.TYPE_VIDEO_DATA, PhoneMirrorProtocol.FLAG_NONE, 4, 150, p2Payload, p2Payload.length);
        PhoneMirrorProtocol.UdpIngestResult p4Res = reasm.ingest(p4Frags[0], p4Frags[0].length);
        check(p4Res.frame == null && p4Res.requestIdr && reasm.lostVideoFrameCount() == 1L,
                "Missing P-frame #3 suppresses broken P-frame #4 and triggers instant IDR request");

        // Audio UDP packet bypasses video awaitingKeyframe cleanly!
        byte[] aacPayload = new byte[]{1, 2, 3, 4, 5, 6};
        byte[][] aacFrags = PhoneMirrorProtocol.fragmentUdpFrame(
                sid, PhoneMirrorProtocol.TYPE_AUDIO_DATA, 0, 1, 155, aacPayload, aacPayload.length);
        PhoneMirrorProtocol.UdpIngestResult aacRes = reasm.ingest(aacFrags[0], aacFrags[0].length);
        check(aacRes.frame != null && aacRes.frame.type == PhoneMirrorProtocol.TYPE_AUDIO_DATA
                && Arrays.equals(aacRes.frame.payload, aacPayload),
                "Audio UDP frame flows cleanly even while video awaits IDR");

        // Fresh IDR #5 clears awaitingKeyframe and delivers immediately
        byte[][] key5Frags = PhoneMirrorProtocol.fragmentUdpFrame(
                sid, PhoneMirrorProtocol.TYPE_VIDEO_DATA, PhoneMirrorProtocol.FLAG_KEYFRAME, 5, 167, p2Payload, p2Payload.length);
        PhoneMirrorProtocol.UdpIngestResult key5Res = reasm.ingest(key5Frags[0], key5Frags[0].length);
        check(key5Res.frame != null && !key5Res.requestIdr && key5Res.frame.isKeyframe(),
                "Fresh IDR #5 immediately resumes smooth video");

        // PtsPacer: smooths Wi-Fi arrival clump (3 frames arriving in 1ms) into exact 16.67ms VSYNC spacing!
        PhoneMirrorProtocol.PtsPacer pacer = new PhoneMirrorProtocol.PtsPacer(55_000_000L);
        long t0 = 1_000_000_000L;
        long r1 = pacer.computeRenderTimestampNs(0L, t0);
        long r2 = pacer.computeRenderTimestampNs(16_667L, t0 + 400_000L); // arrived 0.4ms later in clump
        long r3 = pacer.computeRenderTimestampNs(33_333L, t0 + 800_000L); // arrived 0.8ms later in clump
        check(r1 == t0 + 55_000_000L, "First frame gets 55ms jitter cushion");
        check(Math.abs((r2 - r1) - 16_667_000L) < 2_000L, "Clumped frame 2 paced cleanly +16.67ms after frame 1");
        check(Math.abs((r3 - r2) - 16_666_000L) < 2_000L, "Clumped frame 3 paced cleanly +16.67ms after frame 2");

        // Static pause (screen untouched for 2 seconds): re-anchors immediately without 2s delay!
        long tAfterPause = t0 + 2_000_000_000L;
        long r4 = pacer.computeRenderTimestampNs(2_000_000L, tAfterPause);
        check(r4 == tAfterPause + 55_000_000L, "Resuming after static pause re-anchors cleanly at +55ms");

        // Anti-collision VSYNC guard: duplicate/rapid PTS never schedules <12ms after prior frame
        long r5 = pacer.computeRenderTimestampNs(2_001_000L, tAfterPause + 1_000_000L);
        check((r5 - r4) >= 12_000_000L, "PtsPacer enforces >=12ms VSYNC spacing to prevent BLAST collisions");

        // Redundant UDP TYPE_BYE passes cleanly through UdpFrameReassembler
        byte[][] byeFrags = PhoneMirrorProtocol.fragmentUdpFrame(
                sid, PhoneMirrorProtocol.TYPE_BYE, 0, 99, 250, new byte[0], 0);
        PhoneMirrorProtocol.UdpIngestResult byeRes = reasm.ingest(byeFrags[0], byeFrags[0].length);
        check(byeRes.frame != null && byeRes.frame.type == PhoneMirrorProtocol.TYPE_BYE && !byeRes.requestIdr,
                "UDP TYPE_BYE passes through reassembler for instant clean exit");

        // TYPE_VOLUME wire framing round-trip (Up / Down / Mute)
        try {
            ByteArrayOutputStream vOut = new ByteArrayOutputStream();
            PhoneMirrorProtocol.writeFrame(vOut, new PhoneMirrorProtocol.Frame(
                    PhoneMirrorProtocol.TYPE_VOLUME, PhoneMirrorProtocol.VOL_ACTION_UP, 0, 300, new byte[0]));
            PhoneMirrorProtocol.writeFrame(vOut, new PhoneMirrorProtocol.Frame(
                    PhoneMirrorProtocol.TYPE_VOLUME, PhoneMirrorProtocol.VOL_ACTION_DOWN, 0, 310, new byte[0]));
            PhoneMirrorProtocol.writeFrame(vOut, new PhoneMirrorProtocol.Frame(
                    PhoneMirrorProtocol.TYPE_VOLUME, PhoneMirrorProtocol.VOL_ACTION_MUTE, 0, 320, new byte[0]));
            ByteArrayInputStream vIn = new ByteArrayInputStream(vOut.toByteArray());
            PhoneMirrorProtocol.Frame vu = PhoneMirrorProtocol.readFrame(vIn);
            PhoneMirrorProtocol.Frame vd = PhoneMirrorProtocol.readFrame(vIn);
            PhoneMirrorProtocol.Frame vm = PhoneMirrorProtocol.readFrame(vIn);
            check(vu != null && vu.type == PhoneMirrorProtocol.TYPE_VOLUME && vu.flags == PhoneMirrorProtocol.VOL_ACTION_UP,
                    "TYPE_VOLUME UP round-trips cleanly");
            check(vd != null && vd.type == PhoneMirrorProtocol.TYPE_VOLUME && vd.flags == PhoneMirrorProtocol.VOL_ACTION_DOWN,
                    "TYPE_VOLUME DOWN round-trips cleanly");
            check(vm != null && vm.type == PhoneMirrorProtocol.TYPE_VOLUME && vm.flags == PhoneMirrorProtocol.VOL_ACTION_MUTE,
                    "TYPE_VOLUME MUTE round-trips cleanly");
        } catch (Exception e) {
            throw new AssertionError("TYPE_VOLUME round-trip failed: " + e.getMessage(), e);
        }

        // v2.26 Adaptive decoder max bounds (portrait & landscape share a single 2400x2160 allocation!)
        int[] portBounds = PhoneMirrorProtocol.computeAdaptiveDecoderMaxBounds(992, 2160);
        int[] landBounds = PhoneMirrorProtocol.computeAdaptiveDecoderMaxBounds(2336, 1080);
        check(portBounds.length == 2 && portBounds[0] >= 2400 && portBounds[1] >= 2160,
                "Portrait adaptive bounds cover landscape width & portrait height");
        check(landBounds.length == 2 && landBounds[0] >= 2400 && landBounds[1] >= 2160,
                "Landscape adaptive bounds match portrait adaptive bounds cleanly");

        // v2.26 Album index clamping & wrap-around navigation
        check(PhoneMirrorProtocol.clampAlbumIndex(0, 0, true) == -1, "Empty album returns -1");
        check(PhoneMirrorProtocol.clampAlbumIndex(-1, 15, true) == 14, "Prev from 0 wraps to last item");
        check(PhoneMirrorProtocol.clampAlbumIndex(15, 15, true) == 0, "Next from last wraps to 0");
        check(PhoneMirrorProtocol.clampAlbumIndex(20, 15, false) == 14, "Non-wrapping jump clamps to size-1");
        check(PhoneMirrorProtocol.clampAlbumIndex(-3, 15, false) == 0, "Non-wrapping negative clamps to 0");

        // v2.26 Multi-photo/video Cast Album capacity & JSON round-trip (up to 50+ vacation items)
        check(PhoneMirrorManager.MAX_RETAINED_UPLOADS >= 50 && PhoneMirrorManager.MAX_ALBUM_ITEMS >= 50,
                "TV retains at least 50 cast album items");
        java.util.List<PhoneMirrorManager.CastAlbumItem> vacItems = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String kind = (i % 5 == 4) ? PhoneMirrorManager.MODE_VIDEO : PhoneMirrorManager.MODE_PHOTO;
            vacItems.add(new PhoneMirrorManager.CastAlbumItem(
                    "itm_" + i, kind, "Vacation_" + (i + 1) + (kind.equals("video") ? ".mp4" : ".jpg"),
                    "/cache/mirror_cast/v_" + i, 1_500_000L + i));
        }
        PhoneMirrorManager.CastAlbumSnapshot albSnap =
                new PhoneMirrorManager.CastAlbumSnapshot("alb_vacation", 7, vacItems);
        PhoneMirrorManager.CastAlbumSnapshot albParsed =
                PhoneMirrorManager.CastAlbumSnapshot.fromJsonString(albSnap.toJsonString());
        check("alb_vacation".equals(albParsed.albumId) && albParsed.size() == 20 && albParsed.currentIndex == 7,
                "20-item vacation album snapshot round-trips cleanly");
        check(albParsed.currentItem() != null && "Vacation_8.jpg".equals(albParsed.currentItem().title),
                "Current album item preserved on round-trip");

        // v2.26 Extended MirrorSessionState (album + video seek/pause + rotation) + legacy compatibility
        PhoneMirrorManager.MirrorSessionState extState = new PhoneMirrorManager.MirrorSessionState(
                true, PhoneMirrorManager.MODE_VIDEO, "tok123", "Galaxy S23", "android", "1080p", true,
                1920, 1080, "Beach.mp4", "/cache/beach.mp4", 123456L,
                "alb_vacation", 4, 20, true, 42_500L, 120_000L, 90);
        PhoneMirrorManager.MirrorSessionState extParsed =
                PhoneMirrorManager.MirrorSessionState.fromJsonString(extState.toJsonString());
        check("alb_vacation".equals(extParsed.albumId) && extParsed.albumIndex == 4 && extParsed.albumTotal == 20
                && extParsed.mediaPaused && extParsed.mediaPositionMs == 42_500L
                && extParsed.mediaDurationMs == 120_000L && extParsed.photoRotationDeg == 90,
                "Extended MirrorSessionState album & video seek telemetry round-trips");

        String legacyJson = "{\"active\":true,\"mode\":\"photo\",\"sessionToken\":\"t1\",\"mediaTitle\":\"Old.jpg\"}";
        PhoneMirrorManager.MirrorSessionState legacyParsed =
                PhoneMirrorManager.MirrorSessionState.fromJsonString(legacyJson);
        check(legacyParsed.active && "photo".equals(legacyParsed.mode)
                && legacyParsed.albumIndex == -1 && legacyParsed.albumTotal == 0 && !legacyParsed.mediaPaused,
                "Legacy MirrorSessionState JSON stays 100% backwards-compatible");

        // Quick Cast HTML supports multi-photo album picker
        String quickHtml = PhoneMirrorManager.buildQuickCastWebPageHtml("Living Room", "http://192.168.1.5:8484", "", false, "tok");
        check(quickHtml.contains("multiple") && quickHtml.contains("mirrorAct('next')") && quickHtml.contains("batchId="),
                "Quick Cast web page supports multi-photo album uploads and navigation");

        // v2.27 Universal image/video MIME acceptance (rejecting SVG/HTML) + Magic-byte sniffing
        check("photo".equals(PhoneMirrorProtocol.resolveCastMediaKind("image/avif", "1000048291")),
                "AVIF MIME recognized as photo");
        check("photo".equals(PhoneMirrorProtocol.resolveCastMediaKind("image/bmp", "")),
                "BMP MIME recognized as photo");
        check("".equals(PhoneMirrorProtocol.resolveCastMediaKind("image/svg+xml", "bad.svg")),
                "SVG remains rejected for XSS safety");
        check("video".equals(PhoneMirrorProtocol.resolveCastMediaKind("video/mp2t", "clip")),
                "MPEG-TS video MIME recognized as video");
        check("photo".equals(PhoneMirrorProtocol.sniffCastMediaKindFromMagicBytes(
                new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1}, 4)),
                "JPEG magic bytes sniffed as photo");
        check("photo".equals(PhoneMirrorProtocol.sniffCastMediaKindFromMagicBytes(
                new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p', 'h', 'e', 'i', 'c'}, 12)),
                "HEIC ftyp magic bytes sniffed as photo");
        check("video".equals(PhoneMirrorProtocol.sniffCastMediaKindFromMagicBytes(
                new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p', 'm', 'p', '4', '2'}, 12)),
                "MP4 ftyp magic bytes sniffed as video");
        check("video".equals(PhoneMirrorProtocol.sniffCastMediaKindFromMagicBytes(
                new byte[]{0x1A, 0x45, (byte) 0xDF, (byte) 0xA3}, 4)),
                "MKV/WebM EBML magic bytes sniffed as video");
        check("".equals(PhoneMirrorProtocol.sniffCastMediaKindFromMagicBytes(
                "<html>hello</html>".getBytes(StandardCharsets.UTF_8), 18)),
                "HTML payload rejected by magic-byte sniffer");

        // v2.27 Transfer-Encoding: chunked upload stream decoder + maxBytes guard
        try {
            String chunkedWire = "5\r\nHello\r\n6;ext=1\r\n World\r\n0\r\n\r\n";
            ByteArrayOutputStream decoded = new ByteArrayOutputStream();
            long n = PhoneMirrorProtocol.readChunkedBodyToStream(
                    new ByteArrayInputStream(chunkedWire.getBytes(StandardCharsets.ISO_8859_1)),
                    decoded,
                    1024L);
            check(n == 11L && "Hello World".equals(new String(decoded.toByteArray(), StandardCharsets.UTF_8)),
                    "Chunked transfer-encoding body decoded accurately");

            ByteArrayOutputStream capped = new ByteArrayOutputStream();
            long over = PhoneMirrorProtocol.readChunkedBodyToStream(
                    new ByteArrayInputStream(chunkedWire.getBytes(StandardCharsets.ISO_8859_1)),
                    capped,
                    8L);
            check(over == -1L, "Chunked upload exceeding maxBytes returns -1 cleanly");
        } catch (Exception e) {
            throw new AssertionError("Chunked upload test failed: " + e.getMessage(), e);
        }

        // v2.29 Zero-stutter 60ms PtsPacer + deadband-stabilized AvSyncClock + pre-decode queue hold
        check(PhoneMirrorProtocol.PtsPacer.DEFAULT_JITTER_BUFFER_NS == 60_000_000L,
                "Default PtsPacer cushion set to 60ms to absorb Wi-Fi bursts cleanly");
        PhoneMirrorProtocol.PtsPacer defaultPacer = new PhoneMirrorProtocol.PtsPacer();
        long pNow = 5_000_000_000L;
        check(defaultPacer.computeRenderTimestampNs(0L, pNow) == pNow + 60_000_000L,
                "Default PtsPacer schedules initial frame at +60ms");

        PhoneMirrorProtocol.AvSyncClock sync = new PhoneMirrorProtocol.AvSyncClock();
        long wall0 = 10_000_000_000L;
        long fallbackNs = wall0 + 60_000_000L;
        check(!sync.isLocked(wall0), "AvSyncClock starts unlocked before audio arrives");
        check(sync.computePreDecodeWaitMs(1_000_000L, wall0) == 0L,
                "Unlocked AvSyncClock returns 0ms pre-decode wait");
        check(sync.computeSyncedVideoRenderNs(1_000_000L, fallbackNs, wall0) == fallbackNs,
                "Unlocked AvSyncClock falls back cleanly to 60ms PtsPacer (video-only mode)");

        // Simulate 48kHz stereo audio chunk ending at phone PTS=1020ms, written at TV wall0:
        // 4800 frames buffered ahead (=100ms) + 145ms mixed AudioFlinger HAL -> speaker plays PTS=1020ms at wall0+245ms.
        // Therefore video frame with PTS=1000ms (20ms earlier) should play at (wall0+245ms - 20ms) - 16ms scanout = wall0+209ms!
        // And videoInputThread holds compressed frame in videoQueue for 209ms - 36ms pre-decode lead = 173ms!
        sync.updateFromAudioPlayback(
                1020L,
                9600L,
                4800L,
                wall0 + PhoneMirrorProtocol.AvSyncClock.DEFAULT_SPEAKER_HAL_LATENCY_NS,
                48000,
                wall0);
        check(sync.isLocked(wall0), "AvSyncClock locks immediately on first AudioTrack playhead update");
        check(sync.getLastAudioBufferMs() == 245L, "AvSyncClock tracks combined ring-buffer + HAL audio latency (245ms)");
        long preWaitMs = sync.computePreDecodeWaitMs(1_000_000L, wall0);
        check(preWaitMs == 173L, "Pre-decode queue hold computes exact 173ms (expected 173ms, got " + preWaitMs + "ms)");
        long syncedVid1 = sync.computeSyncedVideoRenderNs(1_000_000L, fallbackNs, wall0);
        check(syncedVid1 == wall0 + 209_000_000L,
                "Video frame paced to exact speaker clock minus 16ms scanout lead (expected +209ms, got "
                        + ((syncedVid1 - wall0) / 1_000_000L) + "ms)");

        // Enforce >=15.8ms VSYNC spacing between consecutive synced video frames (eliminates 60Hz BLAST collisions!)
        long syncedVid2 = sync.computeSyncedVideoRenderNs(1_002_000L, wall0 + 60_000_000L, wall0 + 1_000_000L);
        check((syncedVid2 - syncedVid1) >= 15_800_000L,
                "AvSyncClock enforces >=15.8ms VSYNC spacing between adjacent frames");

        // Rotation preserves audio clock lock while clearing previous video pacing timestamp
        sync.resetVideoPacingOnly();
        check(sync.isLocked(wall0 + 100_000_000L), "resetVideoPacingOnly preserves live audio lip-sync lock across rotation");

        // +-14ms deadband keeps smoothedOffsetNs bit-for-bit frozen across normal 10ms DMA tick jitter
        long baselineLeadMs = (syncedVid1 - wall0) / 1_000_000L; // 209ms
        sync.updateFromAudioPlayback(
                1040L,
                10560L,
                5280L, // 110ms ring + 145ms HAL = 255ms (+10ms DMA jitter inside +-14ms deadband -> 0 shift!)
                wall0 + 20_000_000L + PhoneMirrorProtocol.AvSyncClock.DEFAULT_SPEAKER_HAL_LATENCY_NS,
                48000,
                wall0 + 20_000_000L);
        long afterDeadbandVid = sync.computeSyncedVideoRenderNs(1_020_000L, wall0 + 80_000_000L, wall0 + 20_000_000L);
        long afterDeadbandLead = (afterDeadbandVid - (wall0 + 20_000_000L)) / 1_000_000L;
        check(afterDeadbandLead == baselineLeadMs,
                "+-14ms deadband freezes VSYNC offset cleanly across 10ms DMA jitter (base="
                        + baselineLeadMs + "ms, after=" + afterDeadbandLead + "ms)");

        // Single-sample AudioTrack glitch (>120ms spike) is rejected without snapping video VSYNCs!
        sync.updateFromAudioPlayback(
                1060L,
                10560L,
                10560L, // 0ms ring -> -100ms/-150ms glitch outlier
                wall0 + 40_000_000L,
                48000,
                wall0 + 40_000_000L);
        long afterGlitchVid = sync.computeSyncedVideoRenderNs(1_040_000L, wall0 + 100_000_000L, wall0 + 40_000_000L);
        long afterGlitchLead = (afterGlitchVid - (wall0 + 40_000_000L)) / 1_000_000L;
        check(afterGlitchLead == baselineLeadMs,
                "Single-sample AudioTrack stall glitch is rejected without snapping video VSYNCs");

        // Stale audio (>1.5s without audio chunks) automatically falls back to smooth 60ms PtsPacer
        long staleWall = wall0 + 2_000_000_000L;
        long staleFallback = staleWall + 60_000_000L;
        check(!sync.isLocked(staleWall), "AvSyncClock reports unlocked when audio goes stale (>1.5s)");
        check(sync.computePreDecodeWaitMs(3_000_000L, staleWall) == 0L, "Stale audio returns 0ms pre-decode wait");
        check(sync.computeSyncedVideoRenderNs(3_000_000L, staleFallback, staleWall) == staleFallback,
                "Stale audio seamlessly reverts to 60ms PtsPacer");

        // v2.30 Cast Photo/Video Pinch-to-Zoom & Pan clamping
        PhoneMirrorProtocol.ZoomTransform zIdentity = PhoneMirrorProtocol.clampCastZoom(1.0f, 0.4f, -0.3f);
        check(zIdentity.scale == 1.0f && zIdentity.panX == 0.0f && zIdentity.panY == 0.0f,
                "1.0x zoom forces pan offsets back to centered (0, 0)");
        PhoneMirrorProtocol.ZoomTransform z2x = PhoneMirrorProtocol.clampCastZoom(2.0f, 0.8f, -0.9f);
        check(Math.abs(z2x.scale - 2.0f) < 0.001f && Math.abs(z2x.panX - 0.5f) < 0.001f && Math.abs(z2x.panY + 0.5f) < 0.001f,
                "2.0x zoom clamps pan cleanly to +-0.5 stage fraction");
        PhoneMirrorProtocol.ZoomTransform zMax = PhoneMirrorProtocol.clampCastZoom(12.0f, 5.0f, -5.0f);
        check(Math.abs(zMax.scale - 6.0f) < 0.001f && Math.abs(zMax.panX - 2.5f) < 0.001f && Math.abs(zMax.panY + 2.5f) < 0.001f,
                "Oversized zoom clamps safely to 6.0x and +-2.5 pan bounds");
        PhoneMirrorProtocol.ZoomTransform zNaN = PhoneMirrorProtocol.clampCastZoom(Float.NaN, Float.POSITIVE_INFINITY, Float.NaN);
        check(zNaN.scale == 1.0f && zNaN.panX == 0.0f && zNaN.panY == 0.0f,
                "NaN/Infinite zoom inputs normalize safely to identity");
    }
}
