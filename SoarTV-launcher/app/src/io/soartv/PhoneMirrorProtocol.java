package io.soartv;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Locale;

/**
 * Shared low-latency binary framing protocol, stage geometry calculator, and media validation
 * utilities for SoarTV native Phone Mirroring &amp; Casting.
 *
 * <p><b>Why:</b> Isolates all wire-format framing, aspect-ratio fitting, quality preset resolution,
 * and upload validation into a pure-Java module with zero Android runtime dependencies so every
 * edge case can be exhaustively verified on a headless JVM.
 *
 * <p><b>What:</b> Encodes/decodes length-prefixed 16-byte header frames ({@code "STVM"} magic)
 * carrying H.264 Annex-B video NALs, 48kHz stereo 16-bit PCM audio, live orientation updates,
 * and authenticated session handshakes over LAN TCP port {@value #MIRROR_TCP_PORT}.
 */
public final class PhoneMirrorProtocol {
    private PhoneMirrorProtocol() {}

    /** Dedicated local LAN TCP port for low-latency H.264 + PCM screen mirroring. */
    public static final int MIRROR_TCP_PORT = 8486;

    /** 4-byte ASCII magic header {@code "STVM"} (SoarTV Mirror). */
    public static final int MAGIC = 0x5354564D;

    /** Fixed binary header length in bytes: magic(4) + type(1) + flags(1) + extra(2) + len(4) + ts(4). */
    public static final int HEADER_BYTES = 16;

    /** Hard cap per single binary frame payload (4 MiB) to protect TV RAM from malformed packets. */
    public static final int MAX_FRAME_PAYLOAD_BYTES = 4 * 1024 * 1024;

    /** Hard upload caps for direct Wi-Fi Camera Roll casting (iPhone &amp; Android). */
    public static final long MAX_PHOTO_UPLOAD_BYTES = 35L * 1024L * 1024L;
    public static final long MAX_VIDEO_UPLOAD_BYTES = 250L * 1024L * 1024L;

    // Binary Frame Types
    public static final int TYPE_HELLO = 0x01;
    public static final int TYPE_VIDEO_CONFIG = 0x02;
    public static final int TYPE_VIDEO_DATA = 0x03;
    public static final int TYPE_AUDIO_CONFIG = 0x04;
    public static final int TYPE_AUDIO_DATA = 0x05;
    public static final int TYPE_ROTATION = 0x06;
    public static final int TYPE_KEEPALIVE = 0x07;
    public static final int TYPE_BYE = 0x08;
    public static final int TYPE_ACK = 0x09;

    // Frame Flags
    public static final int FLAG_NONE = 0x00;
    public static final int FLAG_KEYFRAME = 0x01;
    public static final int FLAG_CONFIG = 0x02;

    /** Immutable binary protocol frame. */
    public static final class Frame {
        public final int type;
        public final int flags;
        public final int extra;
        public final int timestampMs;
        public final byte[] payload;

        public Frame(int type, int flags, int extra, int timestampMs, byte[] payload) {
            this.type = type & 0xFF;
            this.flags = flags & 0xFF;
            this.extra = extra & 0xFFFF;
            this.timestampMs = timestampMs;
            this.payload = payload == null ? new byte[0] : payload;
        }

        public String payloadUtf8() {
            return new String(payload, StandardCharsets.UTF_8);
        }

        public boolean isKeyframe() {
            return (flags & FLAG_KEYFRAME) != 0;
        }
    }

    /** Immutable computed TV display viewport for portrait or landscape phone mirroring. */
    public static final class StageRect {
        public final int left;
        public final int top;
        public final int width;
        public final int height;
        public final boolean landscape;

        public StageRect(int left, int top, int width, int height, boolean landscape) {
            this.left = left;
            this.top = top;
            this.width = width;
            this.height = height;
            this.landscape = landscape;
        }
    }

    /** Immutable H.264 encoder preset shared between Phone Remote and TV Mirror Receiver. */
    public static final class QualityPreset {
        public final String id;
        public final String label;
        public final int maxShortEdge;
        public final int maxLongEdge;
        public final int fps;
        public final int bitrateBps;

        public QualityPreset(String id, String label, int maxShortEdge, int maxLongEdge, int fps, int bitrateBps) {
            this.id = id;
            this.label = label;
            this.maxShortEdge = maxShortEdge;
            this.maxLongEdge = maxLongEdge;
            this.fps = fps;
            this.bitrateBps = bitrateBps;
        }
    }

    /** Immutable computed encoder dimensions and proportionally scaled VirtualDisplay DPI. */
    public static final class EncodeSpec {
        public final int width;
        public final int height;
        public final int dpi;
        public final int fps;
        public final int bitrateBps;

        public EncodeSpec(int width, int height, int dpi, int fps, int bitrateBps) {
            this.width = width;
            this.height = height;
            this.dpi = dpi;
            this.fps = fps;
            this.bitrateBps = bitrateBps;
        }
    }

    /**
     * Thread-safe GOP-safe bounded low-latency video frame queue that prevents multi-second
     * Wi-Fi/decoder backlog buildup without ever corrupting an H.264 reference chain.
     *
     * <p><b>Why:</b> Dropping a single P-frame in the middle of a GOP while continuing to feed
     * subsequent P-frames freezes hardware decoders until the next IDR. Instead, normal small
     * bursts flow untouched; only genuine overflow ({@code >= maxDataFrames}) flushes pending
     * frames and enters {@code awaitingKeyframe} mode until the next clean IDR arrives.
     */
    public static final class BoundedVideoQueue {
        /** Only flush older frames on a fresh IDR when backlog genuinely exceeds ~200ms (12 frames). */
        private static final int KEYFRAME_FLUSH_THRESHOLD = 12;

        private final int maxDataFrames;
        private final ArrayDeque<Frame> queue = new ArrayDeque<>();
        private long droppedFrames = 0L;
        private boolean awaitingKeyframe = false;
        private boolean closed = false;

        public BoundedVideoQueue(int maxDataFrames) {
            this.maxDataFrames = Math.max(1, maxDataFrames);
        }

        /**
         * Enqueues a video frame with strict GOP integrity. Config frames are never dropped;
         * normal pipelined frames flow in order; genuine overflow drops the broken GOP tail and
         * waits cleanly for the next IDR keyframe.
         *
         * @return {@code true} if one or more frames were dropped to stay real-time &amp; GOP-clean.
         */
        public synchronized boolean offer(Frame frame) {
            if (closed || frame == null) return false;
            boolean droppedAny = false;
            if (frame.type == TYPE_VIDEO_DATA) {
                if (frame.isKeyframe()) {
                    awaitingKeyframe = false;
                    int dataCount = countVideoDataLocked();
                    if (dataCount >= KEYFRAME_FLUSH_THRESHOLD) {
                        droppedFrames += clearVideoDataKeepConfigLocked();
                        droppedAny = true;
                    }
                } else {
                    if (awaitingKeyframe) {
                        // Drop orphaned P-frames until the next clean IDR arrives.
                        droppedFrames++;
                        return true;
                    }
                    int dataCount = countVideoDataLocked();
                    if (dataCount >= maxDataFrames) {
                        // Genuine backlog overflow: clear stale GOP frames + skip this P-frame until next IDR.
                        droppedFrames += clearVideoDataKeepConfigLocked() + 1L;
                        awaitingKeyframe = true;
                        notifyAll();
                        return true;
                    }
                }
            }
            queue.addLast(frame);
            notifyAll();
            return droppedAny;
        }

        /** Blocks until a frame is available or the queue is closed. */
        public synchronized Frame take(long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + Math.max(1L, timeoutMs);
            while (!closed && queue.isEmpty()) {
                long rem = deadline - System.currentTimeMillis();
                if (rem <= 0L) return null;
                wait(rem);
            }
            if (closed && queue.isEmpty()) return null;
            return queue.pollFirst();
        }

        public synchronized void clear() {
            queue.clear();
            awaitingKeyframe = false;
            notifyAll();
        }

        public synchronized void close() {
            closed = true;
            awaitingKeyframe = false;
            queue.clear();
            notifyAll();
        }

        public synchronized int size() {
            return queue.size();
        }

        public synchronized long droppedCount() {
            return droppedFrames;
        }

        public synchronized boolean isAwaitingKeyframe() {
            return awaitingKeyframe;
        }

        private int countVideoDataLocked() {
            int count = 0;
            for (Frame existing : queue) {
                if (existing.type == TYPE_VIDEO_DATA) count++;
            }
            return count;
        }

        private long clearVideoDataKeepConfigLocked() {
            long removed = 0L;
            ArrayDeque<Frame> kept = new ArrayDeque<>(queue.size());
            for (Frame existing : queue) {
                if (existing.type == TYPE_VIDEO_DATA) {
                    removed++;
                } else {
                    kept.addLast(existing);
                }
            }
            queue.clear();
            queue.addAll(kept);
            return removed;
        }
    }

    public static final QualityPreset PRESET_1080P60 =
            new QualityPreset("1080p", "1080p · 60fps", 1080, 2400, 60, 5_500_000);
    public static final QualityPreset PRESET_720P60 =
            new QualityPreset("720p", "720p · 60fps", 720, 1600, 60, 3_800_000);
    public static final QualityPreset PRESET_SMOOTH =
            new QualityPreset("smooth", "720p · 30fps", 720, 1600, 30, 2_400_000);

    /**
     * Computes crisp hardware-aligned encode dimensions and proportionally scaled VirtualDisplay DPI
     * that fit cleanly within both {@code preset.maxShortEdge} and {@code preset.maxLongEdge}
     * (keeping height {@code <= 2160} so every 4K Android TV hardware decoder decodes natively
     * without downscaling blur).
     */
    public static EncodeSpec computeEncodeDimensions(
            int rawW, int rawH, int rawDpi, QualityPreset preset, int alignment) {
        QualityPreset p = preset == null ? PRESET_1080P60 : preset;
        int safeW = Math.max(360, rawW);
        int safeH = Math.max(360, rawH);
        int safeDpi = Math.max(120, rawDpi);
        int align = Math.max(2, alignment);

        int shortEdge = Math.min(safeW, safeH);
        int longEdge = Math.max(safeW, safeH);
        float scaleShort = shortEdge > p.maxShortEdge ? ((float) p.maxShortEdge / (float) shortEdge) : 1f;
        float scaleLong = longEdge > p.maxLongEdge ? ((float) p.maxLongEdge / (float) longEdge) : 1f;
        float scale = Math.min(1f, Math.min(scaleShort, scaleLong));

        int w = alignDownBounded(Math.round(safeW * scale), align, 320);
        int h = alignDownBounded(Math.round(safeH * scale), align, 320);
        // Never exceed 2160 vertical pixels so 4K TV hardware decoders stay within 4K UHD limits.
        if (h > 2160) {
            float cap = 2160f / (float) h;
            h = alignDownBounded(2160, align, 320);
            w = alignDownBounded(Math.round(w * cap), align, 320);
        }
        int scaledDpi = Math.max(120, Math.round(safeDpi * ((float) Math.max(w, h) / (float) longEdge)));
        return new EncodeSpec(w, h, scaledDpi, p.fps, p.bitrateBps);
    }

    private static int alignDownBounded(int val, int align, int minVal) {
        int aligned = (val / align) * align;
        return Math.max(minVal, aligned);
    }

    /** Resolves a quality preset key ({@code "auto"}, {@code "1080p"}, {@code "720p"}, {@code "smooth"}). */
    public static QualityPreset resolveQualityPreset(String rawKey) {
        if (rawKey == null) return PRESET_1080P60;
        String norm = rawKey.trim().toLowerCase(Locale.ROOT);
        if ("720p".equals(norm) || "720".equals(norm) || "balanced".equals(norm)) return PRESET_720P60;
        if ("smooth".equals(norm) || "low".equals(norm) || "saver".equals(norm) || "30fps".equals(norm)) {
            return PRESET_SMOOTH;
        }
        return PRESET_1080P60;
    }

    /** Writes a single framed packet to {@code out} with strict payload length validation. */
    public static void writeFrame(OutputStream out, Frame frame) throws IOException {
        if (out == null || frame == null) throw new IllegalArgumentException("null stream or frame");
        byte[] data = frame.payload;
        if (data.length > MAX_FRAME_PAYLOAD_BYTES) {
            throw new IOException("Mirror frame exceeds maximum size: " + data.length);
        }
        DataOutputStream dos = (out instanceof DataOutputStream) ? (DataOutputStream) out : new DataOutputStream(out);
        dos.writeInt(MAGIC);
        dos.writeByte(frame.type & 0xFF);
        dos.writeByte(frame.flags & 0xFF);
        dos.writeShort(frame.extra & 0xFFFF);
        dos.writeInt(data.length);
        dos.writeInt(frame.timestampMs);
        if (data.length > 0) {
            dos.write(data);
        }
        dos.flush();
    }

    /** Writes a UTF-8 JSON control frame (HELLO, AUDIO_CONFIG, ROTATION, ACK, BYE). */
    public static void writeJsonFrame(OutputStream out, int type, String json, int timestampMs) throws IOException {
        byte[] bytes = (json == null ? "{}" : json).getBytes(StandardCharsets.UTF_8);
        writeFrame(out, new Frame(type, FLAG_NONE, 0, timestampMs, bytes));
    }

    /**
     * Reads one framed packet from {@code in}. Returns {@code null} on clean EOF before header.
     * Throws {@link IOException} if magic or payload length is invalid.
     */
    public static Frame readFrame(InputStream in) throws IOException {
        if (in == null) throw new IllegalArgumentException("null stream");
        DataInputStream dis = (in instanceof DataInputStream) ? (DataInputStream) in : new DataInputStream(in);
        int b0 = dis.read();
        if (b0 < 0) return null;
        int b1 = dis.read();
        int b2 = dis.read();
        int b3 = dis.read();
        if ((b1 | b2 | b3) < 0) throw new EOFException("Truncated mirror frame magic");
        int magic = ((b0 & 0xFF) << 24) | ((b1 & 0xFF) << 16) | ((b2 & 0xFF) << 8) | (b3 & 0xFF);
        if (magic != MAGIC) {
            throw new IOException("Invalid mirror frame magic: 0x" + Integer.toHexString(magic));
        }
        int type = dis.readUnsignedByte();
        int flags = dis.readUnsignedByte();
        int extra = dis.readUnsignedShort();
        int payloadLen = dis.readInt();
        int timestampMs = dis.readInt();
        if (payloadLen < 0 || payloadLen > MAX_FRAME_PAYLOAD_BYTES) {
            throw new IOException("Invalid mirror frame payload length: " + payloadLen);
        }
        byte[] payload = new byte[payloadLen];
        if (payloadLen > 0) {
            dis.readFully(payload);
        }
        return new Frame(type, flags, extra, timestampMs, payload);
    }

    /**
     * Computes exact aspect-preserving stage coordinates on a 16:9 / 4K TV display.
     *
     * <p>Portrait phone streams ({@code srcH > srcW}) fill vertical height cleanly centered over
     * SoarTV's Twilight Aurora flanks; landscape phone streams ({@code srcW >= srcH}) expand
     * edge-to-edge across the TV without cropping UI elements.
     */
    public static StageRect computeMirrorStageRect(int tvW, int tvH, int srcW, int srcH) {
        int safeTvW = Math.max(1, tvW);
        int safeTvH = Math.max(1, tvH);
        if (srcW <= 0 || srcH <= 0) {
            int defaultW = Math.max(1, Math.round(safeTvH * (9f / 16f)));
            int left = Math.max(0, (safeTvW - defaultW) / 2);
            return new StageRect(left, 0, Math.min(safeTvW, defaultW), safeTvH, false);
        }
        boolean landscape = srcW >= srcH;
        float tvAspect = (float) safeTvW / (float) safeTvH;
        float srcAspect = (float) srcW / (float) srcH;

        int drawW;
        int drawH;
        if (srcAspect > tvAspect) {
            drawW = safeTvW;
            drawH = Math.max(1, Math.round(safeTvW / srcAspect));
        } else {
            drawH = safeTvH;
            drawW = Math.max(1, Math.round(safeTvH * srcAspect));
        }
        int left = Math.max(0, (safeTvW - drawW) / 2);
        int top = Math.max(0, (safeTvH - drawH) / 2);
        return new StageRect(left, top, Math.min(safeTvW, drawW), Math.min(safeTvH, drawH), landscape);
    }

    /**
     * Normalizes an uploaded Camera Roll file's media type ({@code "photo"}, {@code "video"}, or
     * {@code ""}) strictly from MIME type and file extension so arbitrary executable files are rejected.
     */
    public static String resolveCastMediaKind(String mimeType, String filename) {
        String mime = mimeType == null ? "" : mimeType.trim().toLowerCase(Locale.ROOT);
        int semi = mime.indexOf(';');
        if (semi >= 0) mime = mime.substring(0, semi).trim();

        if ("image/jpeg".equals(mime) || "image/jpg".equals(mime) || "image/png".equals(mime)
                || "image/webp".equals(mime) || "image/heic".equals(mime) || "image/heif".equals(mime)
                || "image/gif".equals(mime)) {
            return "photo";
        }
        if ("video/mp4".equals(mime) || "video/quicktime".equals(mime) || "video/webm".equals(mime)
                || "video/3gpp".equals(mime) || "video/x-matroska".equals(mime) || "video/m4v".equals(mime)) {
            return "video";
        }
        String name = filename == null ? "" : filename.trim().toLowerCase(Locale.ROOT);
        if (name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png")
                || name.endsWith(".webp") || name.endsWith(".heic") || name.endsWith(".heif")
                || name.endsWith(".gif")) {
            return "photo";
        }
        if (name.endsWith(".mp4") || name.endsWith(".mov") || name.endsWith(".m4v")
                || name.endsWith(".webm") || name.endsWith(".mkv") || name.endsWith(".3gp")) {
            return "video";
        }
        return "";
    }

    /** Returns the maximum allowed upload byte size for {@code kind} ({@code "photo"} or {@code "video"}). */
    public static long maxUploadBytesForKind(String kind) {
        if ("photo".equals(kind)) return MAX_PHOTO_UPLOAD_BYTES;
        if ("video".equals(kind)) return MAX_VIDEO_UPLOAD_BYTES;
        return 0L;
    }

    /** Picks a safe lowercase file extension matching {@code kind} and original filename. */
    public static String safeExtensionForUpload(String kind, String mimeType, String filename) {
        String name = filename == null ? "" : filename.trim().toLowerCase(Locale.ROOT);
        if ("photo".equals(kind)) {
            if (name.endsWith(".png") || "image/png".equalsIgnoreCase(mimeType)) return ".png";
            if (name.endsWith(".webp") || "image/webp".equalsIgnoreCase(mimeType)) return ".webp";
            if (name.endsWith(".heic") || "image/heic".equalsIgnoreCase(mimeType)) return ".heic";
            if (name.endsWith(".gif") || "image/gif".equalsIgnoreCase(mimeType)) return ".gif";
            return ".jpg";
        }
        if ("video".equals(kind)) {
            if (name.endsWith(".mov") || "video/quicktime".equalsIgnoreCase(mimeType)) return ".mov";
            if (name.endsWith(".webm") || "video/webm".equalsIgnoreCase(mimeType)) return ".webm";
            if (name.endsWith(".mkv") || "video/x-matroska".equalsIgnoreCase(mimeType)) return ".mkv";
            return ".mp4";
        }
        return ".bin";
    }

    /** Constant-time string equality check for mirror session token verification. */
    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.isEmpty() || a.length() != b.length()) return false;
        int diff = 0;
        for (int i = 0; i < a.length(); i++) {
            diff |= (a.charAt(i) ^ b.charAt(i));
        }
        return diff == 0;
    }
}
