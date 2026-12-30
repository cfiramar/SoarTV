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

    /** Dedicated local LAN TCP port for low-latency H.264/HEVC control &amp; fallback framing. */
    public static final int MIRROR_TCP_PORT = 8486;

    /** Dedicated local LAN UDP port for zero-HoL-blocking video &amp; audio media datagrams. */
    public static final int MIRROR_UDP_PORT = 8487;

    /** 4-byte ASCII magic header {@code "STVM"} (SoarTV Mirror TCP control/media). */
    public static final int MAGIC = 0x5354564D;

    /** 4-byte ASCII magic header {@code "STVU"} (SoarTV Mirror UDP media datagram). */
    public static final int UDP_MAGIC = 0x53545655;

    /** Fixed TCP binary header length: magic(4) + type(1) + flags(1) + extra(2) + len(4) + ts(4). */
    public static final int HEADER_BYTES = 16;

    /** Fixed UDP chunk header length: magic(4) + sessionId(4) + type(1) + flags(1) + fragIdx(1) + fragCnt(1) + seq(4) + ptsMs(4). */
    public static final int UDP_HEADER_BYTES = 20;

    /** MTU-safe UDP fragment payload cap (20B header + 1360B payload + 28B IP/UDP = 1408B &lt; 1500 MTU). */
    public static final int UDP_MAX_FRAG_PAYLOAD = 1360;

    /** Hard cap per single binary frame payload (4 MiB) to protect TV RAM from malformed packets. */
    public static final int MAX_FRAME_PAYLOAD_BYTES = 4 * 1024 * 1024;

    /** Hard upload caps for direct Wi-Fi Camera Roll casting (iPhone &amp; Android, incl. 50MP photos &amp; 4K60 videos). */
    public static final long MAX_PHOTO_UPLOAD_BYTES = 60L * 1024L * 1024L;
    public static final long MAX_VIDEO_UPLOAD_BYTES = 600L * 1024L * 1024L;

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
    /** TV -&gt; Phone instant feedback over TCP requesting an immediate IDR keyframe after UDP loss. */
    public static final int TYPE_REQUEST_IDR = 0x0A;
    /** Phone -&gt; TV remote volume control over TCP ({@code flags}: 1=Up, 2=Down, 3=Toggle Mute). */
    public static final int TYPE_VOLUME = 0x0B;

    // Volume control action flags for TYPE_VOLUME
    public static final int VOL_ACTION_UP = 0x01;
    public static final int VOL_ACTION_DOWN = 0x02;
    public static final int VOL_ACTION_MUTE = 0x03;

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
        /**
         * Only flush older frames on a fresh IDR when backlog genuinely exceeds ~600ms (36 frames)
         * so holding 10-16 compressed frames (~180-250ms) for TV speaker A/V lip-sync never causes
         * false keyframe drops.
         */
        private static final int KEYFRAME_FLUSH_THRESHOLD = 36;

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
            new QualityPreset("1080p", "1080p · 60fps", 1080, 2400, 60, 6_500_000);
    public static final QualityPreset PRESET_720P60 =
            new QualityPreset("720p", "720p · 60fps", 720, 1600, 60, 6_000_000);
    public static final QualityPreset PRESET_SMOOTH =
            new QualityPreset("smooth", "720p · 30fps", 720, 1600, 30, 3_500_000);

    /**
     * Computes adaptive-playback {@code KEY_MAX_WIDTH} / {@code KEY_MAX_HEIGHT} bounds so a single
     * hardware {@code MediaCodec} decoder can seamlessly transition between portrait and landscape
     * orientations (e.g. {@code 992x2160 <-> 2336x1080}) without tearing down the decoder pipeline.
     */
    public static int[] computeAdaptiveDecoderMaxBounds(int width, int height) {
        int safeW = Math.max(360, width);
        int safeH = Math.max(360, height);
        int maxDim = Math.max(safeW, safeH);
        int maxW = Math.max(2400, alignUpBounded(maxDim, 16));
        int maxH = Math.max(2160, alignUpBounded(maxDim, 16));
        return new int[] { Math.min(3840, maxW), Math.min(2160, maxH) };
    }

    private static int alignUpBounded(int val, int align) {
        return ((val + align - 1) / align) * align;
    }

    /**
     * Safely resolves an album item index for Previous / Next / Jump navigation.
     * Returns {@code -1} when {@code size <= 0}.
     */
    public static int clampAlbumIndex(int index, int size, boolean wrap) {
        if (size <= 0) return -1;
        if (wrap) {
            int m = index % size;
            return m < 0 ? (m + size) : m;
        }
        return Math.max(0, Math.min(size - 1, index));
    }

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
     * {@code ""}) strictly from MIME type and file extension so arbitrary executable/script files
     * are rejected while all phone camera formats (HEIC, HEIF, AVIF, JPEG, PNG, WebP, BMP, MP4,
     * MOV, MKV, WebM, AVI, 3GP, TS) are accepted.
     */
    public static String resolveCastMediaKind(String mimeType, String filename) {
        String mime = mimeType == null ? "" : mimeType.trim().toLowerCase(Locale.ROOT);
        int semi = mime.indexOf(';');
        if (semi >= 0) mime = mime.substring(0, semi).trim();

        if (mime.startsWith("image/") && !"image/svg+xml".equals(mime)) {
            return "photo";
        }
        if (mime.startsWith("video/")) {
            return "video";
        }
        String name = filename == null ? "" : filename.trim().toLowerCase(Locale.ROOT);
        if (name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".jfif")
                || name.endsWith(".png") || name.endsWith(".webp") || name.endsWith(".heic")
                || name.endsWith(".heif") || name.endsWith(".avif") || name.endsWith(".gif")
                || name.endsWith(".bmp")) {
            return "photo";
        }
        if (name.endsWith(".mp4") || name.endsWith(".mov") || name.endsWith(".m4v")
                || name.endsWith(".webm") || name.endsWith(".mkv") || name.endsWith(".3gp")
                || name.endsWith(".3g2") || name.endsWith(".avi") || name.endsWith(".ts")
                || name.endsWith(".mpg") || name.endsWith(".mpeg") || name.endsWith(".flv")) {
            return "video";
        }
        return "";
    }

    /**
     * Sniffs {@code "photo"} or {@code "video"} from raw file header magic bytes when Android Photo
     * Picker / Google Photos returns {@code application/octet-stream} with an extensionless name
     * (e.g. {@code "1000048291"}). Returns {@code ""} for unrecognized / non-media payloads.
     */
    public static String sniffCastMediaKindFromMagicBytes(byte[] head, int len) {
        if (head == null || len < 4) return "";
        int b0 = head[0] & 0xFF;
        int b1 = head[1] & 0xFF;
        int b2 = head[2] & 0xFF;
        int b3 = head[3] & 0xFF;

        // JPEG: FF D8 FF
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return "photo";
        // PNG: 89 50 4E 47
        if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return "photo";
        // GIF: "GIF8"
        if (b0 == 'G' && b1 == 'I' && b2 == 'F' && b3 == '8') return "photo";
        // BMP: "BM"
        if (b0 == 'B' && b1 == 'M') return "photo";
        // WebM / Matroska EBML: 1A 45 DF A3
        if (b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3) return "video";

        // RIFF containers: WEBP vs AVI
        if (len >= 12 && b0 == 'R' && b1 == 'I' && b2 == 'F' && b3 == 'F') {
            String sub = new String(head, 8, 4, StandardCharsets.US_ASCII);
            if ("WEBP".equals(sub)) return "photo";
            if ("AVI ".equals(sub)) return "video";
        }

        // ISO Base Media File Format (....ftyp<brand>): HEIC/HEIF/AVIF photos vs MP4/MOV/3GP videos
        if (len >= 12 && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p') {
            String brand = new String(head, 8, 4, StandardCharsets.US_ASCII).toLowerCase(Locale.ROOT);
            if ("heic".equals(brand) || "heix".equals(brand) || "hevc".equals(brand)
                    || "hevx".equals(brand) || "mif1".equals(brand) || "msf1".equals(brand)
                    || "avif".equals(brand) || "avis".equals(brand) || "heim".equals(brand)
                    || "heis".equals(brand)) {
                return "photo";
            }
            if (brand.startsWith("mp4") || brand.startsWith("iso") || brand.startsWith("3gp")
                    || brand.startsWith("3g2") || brand.startsWith("qt") || "m4v ".equals(brand)
                    || "avc1".equals(brand) || "dash".equals(brand) || "mmp4".equals(brand)) {
                return "video";
            }
        }
        return "";
    }

    /**
     * Decodes an HTTP/1.1 {@code Transfer-Encoding: chunked} upload stream directly to {@code out}
     * while enforcing {@code maxBytes} (prevents OOM or disk exhaustion on cloud photo/video streams
     * whose size is unknown ahead of time). Returns total payload bytes written, or {@code -1L} if
     * {@code maxBytes} was exceeded.
     */
    public static long readChunkedBodyToStream(InputStream in, OutputStream out, long maxBytes) throws IOException {
        if (in == null || out == null) throw new IllegalArgumentException("null stream");
        long total = 0L;
        byte[] buf = new byte[16384];
        while (true) {
            String sizeLine = readAsciiLine(in);
            if (sizeLine == null) break;
            String clean = sizeLine.trim();
            int semi = clean.indexOf(';');
            if (semi >= 0) clean = clean.substring(0, semi).trim();
            if (clean.isEmpty()) continue;
            long chunkSize;
            try {
                chunkSize = Long.parseLong(clean, 16);
            } catch (NumberFormatException e) {
                throw new IOException("Invalid chunk size: " + clean);
            }
            if (chunkSize < 0L) throw new IOException("Negative chunk size");
            if (chunkSize == 0L) {
                // Consume optional trailing headers until blank line
                String trail;
                while ((trail = readAsciiLine(in)) != null && !trail.isEmpty()) {
                    // skip trailers
                }
                break;
            }
            if (total + chunkSize > maxBytes) {
                return -1L;
            }
            long rem = chunkSize;
            while (rem > 0L) {
                int want = (int) Math.min(buf.length, rem);
                int n = in.read(buf, 0, want);
                if (n < 0) throw new EOFException("Truncated chunked upload body");
                out.write(buf, 0, n);
                rem -= n;
                total += n;
            }
            // Consume trailing CRLF after chunk payload
            int cr = in.read();
            if (cr == '\r') {
                in.read();
            }
        }
        out.flush();
        return total;
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder(32);
        int b;
        boolean any = false;
        while ((b = in.read()) >= 0) {
            any = true;
            if (b == '\n') break;
            if (b != '\r') {
                sb.append((char) b);
                if (sb.length() > 1024) throw new IOException("Chunk header line too long");
            }
        }
        return any ? sb.toString() : null;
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
            if (name.endsWith(".heif") || "image/heif".equalsIgnoreCase(mimeType)) return ".heif";
            if (name.endsWith(".avif") || "image/avif".equalsIgnoreCase(mimeType)) return ".avif";
            if (name.endsWith(".gif") || "image/gif".equalsIgnoreCase(mimeType)) return ".gif";
            if (name.endsWith(".bmp") || "image/bmp".equalsIgnoreCase(mimeType)) return ".bmp";
            return ".jpg";
        }
        if ("video".equals(kind)) {
            if (name.endsWith(".mov") || "video/quicktime".equalsIgnoreCase(mimeType)) return ".mov";
            if (name.endsWith(".webm") || "video/webm".equalsIgnoreCase(mimeType)) return ".webm";
            if (name.endsWith(".mkv") || "video/x-matroska".equalsIgnoreCase(mimeType)) return ".mkv";
            if (name.endsWith(".avi") || "video/x-msvideo".equalsIgnoreCase(mimeType)) return ".avi";
            if (name.endsWith(".3gp") || "video/3gpp".equalsIgnoreCase(mimeType)) return ".3gp";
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

    /** Derives a non-zero 32-bit FNV-1a session ID from the authenticated mirror session token. */
    public static int deriveSessionId(String token) {
        int h = 0x811C9DC5;
        if (token != null) {
            for (int i = 0; i < token.length(); i++) {
                h ^= (token.charAt(i) & 0xFF);
                h *= 0x01000193;
            }
        }
        return h == 0 ? 1 : h;
    }

    /**
     * Fragments a video or audio payload into MTU-safe {@code "STVU"} UDP datagrams ({@code <= 1380}
     * bytes each). Returns {@code null} if the payload exceeds 255 fragments (~346 KB) so the caller
     * can transparently send an unusually huge frame over the TCP control socket instead.
     */
    public static byte[][] fragmentUdpFrame(
            int sessionId, int type, int flags, int frameSeq, int ptsMs, byte[] payload, int payloadLen) {
        int safeLen = (payload == null || payloadLen <= 0) ? 0 : Math.min(payloadLen, payload.length);
        int fragCount = safeLen == 0 ? 1 : ((safeLen + UDP_MAX_FRAG_PAYLOAD - 1) / UDP_MAX_FRAG_PAYLOAD);
        if (fragCount > 255) return null;
        byte[][] out = new byte[fragCount][];
        for (int i = 0; i < fragCount; i++) {
            int offset = i * UDP_MAX_FRAG_PAYLOAD;
            int chunkLen = Math.min(UDP_MAX_FRAG_PAYLOAD, Math.max(0, safeLen - offset));
            byte[] pkt = new byte[UDP_HEADER_BYTES + chunkLen];
            putIntBe(pkt, 0, UDP_MAGIC);
            putIntBe(pkt, 4, sessionId);
            pkt[8] = (byte) (type & 0xFF);
            pkt[9] = (byte) (flags & 0xFF);
            pkt[10] = (byte) (i & 0xFF);
            pkt[11] = (byte) (fragCount & 0xFF);
            putIntBe(pkt, 12, frameSeq);
            putIntBe(pkt, 16, ptsMs);
            if (chunkLen > 0) {
                System.arraycopy(payload, offset, pkt, UDP_HEADER_BYTES, chunkLen);
            }
            out[i] = pkt;
        }
        return out;
    }

    private static void putIntBe(byte[] buf, int off, int v) {
        buf[off] = (byte) ((v >>> 24) & 0xFF);
        buf[off + 1] = (byte) ((v >>> 16) & 0xFF);
        buf[off + 2] = (byte) ((v >>> 8) & 0xFF);
        buf[off + 3] = (byte) (v & 0xFF);
    }

    private static int getIntBe(byte[] buf, int off) {
        return ((buf[off] & 0xFF) << 24)
                | ((buf[off + 1] & 0xFF) << 16)
                | ((buf[off + 2] & 0xFF) << 8)
                | (buf[off + 3] & 0xFF);
    }

    /** Result of ingesting a single UDP datagram into {@link UdpFrameReassembler}. */
    public static final class UdpIngestResult {
        public final Frame frame;
        public final boolean requestIdr;

        public UdpIngestResult(Frame frame, boolean requestIdr) {
            this.frame = frame;
            this.requestIdr = requestIdr;
        }
    }

    /**
     * Zero-HoL-blocking UDP video/audio frame reassembler with out-of-order tolerance and immediate
     * packet-loss detection ({@code requestIdr}) so TV can request a fresh IDR in &lt;5ms over TCP.
     */
    public static final class UdpFrameReassembler {
        private static final int MAX_INFLIGHT_VIDEO = 8;

        private static final class PartialFrame {
            int seq;
            int flags;
            int ptsMs;
            int fragCount;
            int receivedCount;
            int totalBytes;
            byte[][] chunks;
        }

        private final int expectedSessionId;
        private final PartialFrame[] videoSlots = new PartialFrame[MAX_INFLIGHT_VIDEO];
        private int lastDeliveredVideoSeq = -1;
        private boolean videoAwaitingKeyframe = false;
        private long lostVideoFrames = 0L;

        public UdpFrameReassembler(int expectedSessionId) {
            this.expectedSessionId = expectedSessionId;
        }

        public synchronized void reset() {
            for (int i = 0; i < videoSlots.length; i++) videoSlots[i] = null;
            lastDeliveredVideoSeq = -1;
            videoAwaitingKeyframe = false;
        }

        public synchronized long lostVideoFrameCount() {
            return lostVideoFrames;
        }

        /** Ingests one raw UDP datagram packet ({@code packet[0..len)}). */
        public synchronized UdpIngestResult ingest(byte[] packet, int len) {
            if (packet == null || len < UDP_HEADER_BYTES || len > packet.length) {
                return new UdpIngestResult(null, false);
            }
            if (getIntBe(packet, 0) != UDP_MAGIC) return new UdpIngestResult(null, false);
            if (getIntBe(packet, 4) != expectedSessionId) return new UdpIngestResult(null, false);

            int type = packet[8] & 0xFF;
            int flags = packet[9] & 0xFF;
            int fragIdx = packet[10] & 0xFF;
            int fragCount = packet[11] & 0xFF;
            int seq = getIntBe(packet, 12);
            int ptsMs = getIntBe(packet, 16);
            int payloadLen = len - UDP_HEADER_BYTES;
            if (fragCount <= 0 || fragIdx >= fragCount) return new UdpIngestResult(null, false);

            // Fast path: single-datagram audio (and tiny video) frames need zero slot allocation.
            if (type == TYPE_AUDIO_DATA) {
                if (fragCount != 1) return new UdpIngestResult(null, false);
                byte[] copy = new byte[payloadLen];
                if (payloadLen > 0) System.arraycopy(packet, UDP_HEADER_BYTES, copy, 0, payloadLen);
                return new UdpIngestResult(new Frame(TYPE_AUDIO_DATA, flags, 0, ptsMs, copy), false);
            }
            if (type == TYPE_BYE) {
                return new UdpIngestResult(new Frame(TYPE_BYE, flags, 0, ptsMs, new byte[0]), false);
            }
            if (type != TYPE_VIDEO_DATA) {
                return new UdpIngestResult(null, false);
            }

            boolean isKey = (flags & FLAG_KEYFRAME) != 0;
            // Drop stale packets from frames already passed or evicted.
            if (lastDeliveredVideoSeq >= 0 && seq <= lastDeliveredVideoSeq) {
                return new UdpIngestResult(null, false);
            }
            // While waiting for a clean IDR, ignore P-frame fragments cleanly so we never waste RAM.
            if (videoAwaitingKeyframe && !isKey) {
                return new UdpIngestResult(null, false);
            }

            byte[] chunk = new byte[payloadLen];
            if (payloadLen > 0) System.arraycopy(packet, UDP_HEADER_BYTES, chunk, 0, payloadLen);

            if (fragCount == 1) {
                return finishVideoFrameLocked(seq, flags, ptsMs, chunk);
            }

            PartialFrame slot = findOrAllocSlotLocked(seq, flags, ptsMs, fragCount);
            if (slot.fragCount != fragCount) return new UdpIngestResult(null, false);
            if (slot.chunks[fragIdx] == null) {
                slot.chunks[fragIdx] = chunk;
                slot.receivedCount++;
                slot.totalBytes += payloadLen;
            }
            if (slot.receivedCount < slot.fragCount) {
                // If an even newer frame is already accumulating 3+ frames ahead of an incomplete old
                // frame, detect loss early and request IDR without waiting!
                boolean earlyGap = (lastDeliveredVideoSeq >= 0 && (seq - lastDeliveredVideoSeq) >= 4 && !isKey);
                if (earlyGap && !videoAwaitingKeyframe) {
                    lostVideoFrames++;
                    videoAwaitingKeyframe = true;
                    clearOlderSlotsLocked(seq);
                    return new UdpIngestResult(null, true);
                }
                return new UdpIngestResult(null, false);
            }

            byte[] assembled = new byte[slot.totalBytes];
            int pos = 0;
            for (int i = 0; i < slot.fragCount; i++) {
                byte[] c = slot.chunks[i];
                if (c != null && c.length > 0) {
                    System.arraycopy(c, 0, assembled, pos, c.length);
                    pos += c.length;
                }
            }
            clearSlotLocked(seq);
            return finishVideoFrameLocked(seq, slot.flags, slot.ptsMs, assembled);
        }

        private UdpIngestResult finishVideoFrameLocked(int seq, int flags, int ptsMs, byte[] payload) {
            boolean isKey = (flags & FLAG_KEYFRAME) != 0;
            if (isKey) {
                videoAwaitingKeyframe = false;
                clearOlderSlotsLocked(seq);
                lastDeliveredVideoSeq = seq;
                return new UdpIngestResult(new Frame(TYPE_VIDEO_DATA, flags, 0, ptsMs, payload), false);
            }
            if (lastDeliveredVideoSeq >= 0 && seq > lastDeliveredVideoSeq + 1) {
                // A previous P-frame was lost on Wi-Fi! Stay GOP-clean and trigger instant IDR!
                lostVideoFrames += (seq - lastDeliveredVideoSeq - 1);
                videoAwaitingKeyframe = true;
                clearOlderSlotsLocked(seq + 1);
                return new UdpIngestResult(null, true);
            }
            lastDeliveredVideoSeq = seq;
            clearOlderSlotsLocked(seq);
            return new UdpIngestResult(new Frame(TYPE_VIDEO_DATA, flags, 0, ptsMs, payload), false);
        }

        private PartialFrame findOrAllocSlotLocked(int seq, int flags, int ptsMs, int fragCount) {
            int freeIdx = -1;
            int oldestIdx = 0;
            int oldestSeq = Integer.MAX_VALUE;
            for (int i = 0; i < videoSlots.length; i++) {
                PartialFrame pf = videoSlots[i];
                if (pf == null) {
                    if (freeIdx < 0) freeIdx = i;
                } else if (pf.seq == seq) {
                    return pf;
                } else if (pf.seq < oldestSeq) {
                    oldestSeq = pf.seq;
                    oldestIdx = i;
                }
            }
            int idx = freeIdx >= 0 ? freeIdx : oldestIdx;
            PartialFrame created = new PartialFrame();
            created.seq = seq;
            created.flags = flags;
            created.ptsMs = ptsMs;
            created.fragCount = fragCount;
            created.chunks = new byte[fragCount][];
            videoSlots[idx] = created;
            return created;
        }

        private void clearSlotLocked(int seq) {
            for (int i = 0; i < videoSlots.length; i++) {
                if (videoSlots[i] != null && videoSlots[i].seq == seq) {
                    videoSlots[i] = null;
                }
            }
        }

        private void clearOlderSlotsLocked(int upToSeqExclusive) {
            for (int i = 0; i < videoSlots.length; i++) {
                if (videoSlots[i] != null && videoSlots[i].seq < upToSeqExclusive) {
                    videoSlots[i] = null;
                }
            }
        }
    }

    /**
     * Smooth VSYNC presentation timestamp pacer for {@code MediaCodec.releaseOutputBuffer(idx, tsNs)}.
     *
     * <p><b>Why:</b> Wi-Fi delivers frames in clumps (e.g., 3 frames in 1ms after a 40ms gap).
     * Releasing decoded frames without timestamps causes SurfaceFlinger BLAST to drop clumped frames
     * and stutter. Holding a tiny 55ms jitter cushion maps every frame's true capture PTS onto
     * smooth, evenly spaced hardware VSYNC deadlines while automatically re-anchoring after static
     * pauses or network spikes so latency never drifts.
     */
    public static final class PtsPacer {
        public static final long DEFAULT_JITTER_BUFFER_NS = 60_000_000L;
        /** 15.8ms floor prevents two frames landing in the same 60Hz (16.67ms) BLAST VSYNC window. */
        private static final long MIN_VSYNC_SPACING_NS = 15_800_000L;
        private static final long LATE_PULL_THRESHOLD_NS = 18_000_000L;
        private static final long FUTURE_REANCHOR_THRESHOLD_NS = 240_000_000L;

        private final long jitterBufferNs;
        private boolean anchored = false;
        private long anchorPtsNs = 0L;
        private long anchorWallNs = 0L;
        private long lastScheduledNs = 0L;

        public PtsPacer() {
            this(DEFAULT_JITTER_BUFFER_NS);
        }

        public PtsPacer(long jitterBufferNs) {
            this.jitterBufferNs = Math.max(16_000_000L, jitterBufferNs);
        }

        public synchronized void reset() {
            anchored = false;
            anchorPtsNs = 0L;
            anchorWallNs = 0L;
            lastScheduledNs = 0L;
        }

        /** Computes the monotonic {@code System.nanoTime()} presentation timestamp for {@code framePtsUs}. */
        public synchronized long computeRenderTimestampNs(long framePtsUs, long nowNs) {
            long ptsNs = Math.max(0L, framePtsUs) * 1000L;
            if (!anchored || ptsNs < anchorPtsNs) {
                anchored = true;
                anchorPtsNs = ptsNs;
                anchorWallNs = nowNs + jitterBufferNs;
                lastScheduledNs = anchorWallNs;
                return anchorWallNs;
            }
            long targetNs = anchorWallNs + (ptsNs - anchorPtsNs);
            if (targetNs < nowNs - LATE_PULL_THRESHOLD_NS) {
                // Frame arrived late after a Wi-Fi hiccup: display immediately and re-center buffer.
                anchorPtsNs = ptsNs;
                anchorWallNs = nowNs + jitterBufferNs;
                lastScheduledNs = nowNs;
                return nowNs;
            }
            if (targetNs > nowNs + FUTURE_REANCHOR_THRESHOLD_NS) {
                // Phone screen was static (e.g. paused scrolling) or PTS jumped: re-anchor cleanly.
                anchorPtsNs = ptsNs;
                anchorWallNs = nowNs + jitterBufferNs;
                lastScheduledNs = anchorWallNs;
                return anchorWallNs;
            }
            long scheduled = Math.max(nowNs, targetNs);
            if (lastScheduledNs > 0L && (scheduled - lastScheduledNs) < MIN_VSYNC_SPACING_NS) {
                scheduled = lastScheduledNs + MIN_VSYNC_SPACING_NS;
            }
            lastScheduledNs = scheduled;
            return scheduled;
        }
    }

    /**
     * Closed-loop Audio-to-Video lip-sync clock aligning TV video presentation timestamps directly
     * to the TV speaker's live {@code AudioTrack} output playhead without VSYNC wobble.
     *
     * <p><b>Why:</b> Mixed TV {@code AudioFlinger} pipelines add ~150-240ms of steady latency
     * (far more than hardware video decode). Holding the compressed frames inside
     * {@link BoundedVideoQueue} via {@link #computePreDecodeWaitMs} until ~36ms before their
     * speaker-locked VSYNC deadline absorbs 100% of ~110ms Wi-Fi bursts with zero decoder
     * stalls, zero BLAST collisions ({@code >= 15.8ms} spacing), and rock-solid lip-sync.
     */
    public static final class AvSyncClock {
        /** 1 VSYNC of TV panel scanout lead so pixels light up right as sound leaves the speaker. */
        public static final long DISPLAY_SCANOUT_LEAD_NS = 16_000_000L;
        /** Fallback Android TV mixed AudioFlinger/HAL latency before AudioTrack.getTimestamp locks. */
        public static final long DEFAULT_SPEAKER_HAL_LATENCY_NS = 145_000_000L;
        /** Feed compressed frame to MediaCodec ~36ms before target VSYNC (decode ~12ms + 1-VSYNC cushion). */
        public static final long PRE_DECODE_LEAD_NS = 36_000_000L;
        private static final long MIN_SYNC_LEAD_NS = 16_000_000L;
        private static final long MAX_SYNC_LEAD_NS = 300_000_000L;
        private static final long MAX_PRE_DECODE_WAIT_MS = 210L;
        private static final long MIN_VSYNC_SPACING_NS = 15_800_000L;
        private static final long STALE_AUDIO_TIMEOUT_NS = 1_500_000_000L;
        /** Freeze smoothedOffsetNs inside +-14ms deadband so AudioTrack DMA ticks never jiggle VSYNCs. */
        private static final long DEADBAND_NS = 14_000_000L;
        private static final long MAX_STEP_NS = 1_500_000L;
        private static final long SNAP_ERROR_THRESHOLD_NS = 120_000_000L;
        private static final int SNAP_CONFIRM_COUNT = 4;

        private boolean locked = false;
        private long smoothedOffsetNs = 0L;
        private long lastAudioUpdateNs = 0L;
        private long lastVideoRenderNs = 0L;
        private long lastAudioBufferMs = 0L;
        private long lastVideoLeadMs = 0L;
        private int consecutiveOutliers = 0;

        public synchronized void reset() {
            locked = false;
            smoothedOffsetNs = 0L;
            lastAudioUpdateNs = 0L;
            lastVideoRenderNs = 0L;
            lastAudioBufferMs = 0L;
            lastVideoLeadMs = 0L;
            consecutiveOutliers = 0;
        }

        public synchronized void resetVideoPacingOnly() {
            lastVideoRenderNs = 0L;
        }

        /**
         * Updates the phone-PTS -&gt; TV-speaker-wall-clock mapping from a freshly written PCM chunk
         * and the live {@code AudioTrack} playback timestamp ({@code AudioTrack.getTimestamp()}).
         */
        public synchronized void updateFromAudioPlayback(
                long chunkEndPtsMs,
                long totalFramesWritten,
                long playedFramePos,
                long playedWallNs,
                int sampleRate,
                long nowNs) {
            if (sampleRate <= 0 || chunkEndPtsMs < 0L) return;
            long rawAhead = totalFramesWritten - playedFramePos;
            long maxReasonableFrames = sampleRate; // 1000ms ceiling
            long framesAhead = Math.max(0L, Math.min(maxReasonableFrames, rawAhead));
            long bufferedNs = (framesAhead * 1_000_000_000L) / sampleRate;
            long speakerAtChunkEndNs = playedWallNs + bufferedNs;
            long sampleOffsetNs = speakerAtChunkEndNs - (chunkEndPtsMs * 1_000_000L);

            if (!locked) {
                smoothedOffsetNs = sampleOffsetNs;
                locked = true;
                consecutiveOutliers = 0;
            } else {
                long err = sampleOffsetNs - smoothedOffsetNs;
                long absErr = Math.abs(err);
                if (absErr <= DEADBAND_NS) {
                    // Inside +-14ms deadband: hold offset bit-for-bit steady (zero VSYNC jitter!)
                    consecutiveOutliers = 0;
                } else if (absErr > SNAP_ERROR_THRESHOLD_NS) {
                    // Reject single-chunk AudioTrack HAL glitches; only snap after 4 consecutive outliers
                    consecutiveOutliers++;
                    if (consecutiveOutliers >= SNAP_CONFIRM_COUNT) {
                        smoothedOffsetNs = sampleOffsetNs;
                        consecutiveOutliers = 0;
                    }
                } else {
                    consecutiveOutliers = 0;
                    // Gentle 2% PLL clamped to <=1.5ms per 21ms audio chunk (invisible to human eye)
                    long step = (err * 2L) / 100L;
                    if (step > MAX_STEP_NS) step = MAX_STEP_NS;
                    else if (step < -MAX_STEP_NS) step = -MAX_STEP_NS;
                    smoothedOffsetNs += step;
                }
            }
            lastAudioUpdateNs = nowNs;
            lastAudioBufferMs = Math.max(0L, (speakerAtChunkEndNs - nowNs) / 1_000_000L);
        }

        /**
         * Returns milliseconds that {@code videoInputThread} should hold a compressed frame in
         * {@link BoundedVideoQueue} before feeding {@code MediaCodec}, so the A/V lip-sync delay
         * sits cleanly in compressed RAM rather than exhausting hardware decoder output buffers.
         */
        public synchronized long computePreDecodeWaitMs(long framePtsUs, long nowNs) {
            if (!locked || (nowNs - lastAudioUpdateNs) > STALE_AUDIO_TIMEOUT_NS) {
                return 0L;
            }
            long targetDisplayNs = (Math.max(0L, framePtsUs) * 1000L) + smoothedOffsetNs - DISPLAY_SCANOUT_LEAD_NS;
            long waitNs = (targetDisplayNs - PRE_DECODE_LEAD_NS) - nowNs;
            if (waitNs <= 2_000_000L || waitNs > 450_000_000L) {
                return 0L;
            }
            return Math.min(MAX_PRE_DECODE_WAIT_MS, waitNs / 1_000_000L);
        }

        /**
         * Computes the TV {@code System.nanoTime()} presentation timestamp for a decoded video
         * frame so it displays in exact lip-sync with the TV speaker clock, falling back cleanly
         * to {@code fallbackPacedNs} whenever audio is absent or out of range.
         */
        public synchronized long computeSyncedVideoRenderNs(
                long framePtsUs, long fallbackPacedNs, long nowNs) {
            if (!locked || (nowNs - lastAudioUpdateNs) > STALE_AUDIO_TIMEOUT_NS) {
                lastVideoRenderNs = fallbackPacedNs;
                lastVideoLeadMs = Math.max(0L, (fallbackPacedNs - nowNs) / 1_000_000L);
                return fallbackPacedNs;
            }
            long targetNs = (Math.max(0L, framePtsUs) * 1000L) + smoothedOffsetNs - DISPLAY_SCANOUT_LEAD_NS;
            // Guard against clock mismatch / startup pause transients
            if (targetNs < nowNs - 120_000_000L || targetNs > nowNs + 450_000_000L) {
                lastVideoRenderNs = fallbackPacedNs;
                lastVideoLeadMs = Math.max(0L, (fallbackPacedNs - nowNs) / 1_000_000L);
                return fallbackPacedNs;
            }
            long scheduled = Math.max(nowNs + MIN_SYNC_LEAD_NS, Math.min(nowNs + MAX_SYNC_LEAD_NS, targetNs));
            if (lastVideoRenderNs > 0L && (scheduled - lastVideoRenderNs) < MIN_VSYNC_SPACING_NS) {
                scheduled = Math.min(nowNs + MAX_SYNC_LEAD_NS, lastVideoRenderNs + MIN_VSYNC_SPACING_NS);
            }
            lastVideoRenderNs = scheduled;
            lastVideoLeadMs = Math.max(0L, (scheduled - nowNs) / 1_000_000L);
            return scheduled;
        }

        public synchronized boolean isLocked(long nowNs) {
            return locked && (nowNs - lastAudioUpdateNs) <= STALE_AUDIO_TIMEOUT_NS;
        }

        public synchronized long getLastAudioBufferMs() {
            return lastAudioBufferMs;
        }

        public synchronized long getLastVideoLeadMs() {
            return lastVideoLeadMs;
        }
    }

    /** Immutable clamped Pinch-to-Zoom &amp; Pan transform for Cast Photos &amp; Cast Videos. */
    public static final class ZoomTransform {
        public static final float MIN_SCALE = 1.0f;
        public static final float MAX_SCALE = 6.0f;
        public static final ZoomTransform IDENTITY = new ZoomTransform(1.0f, 0.0f, 0.0f);

        public final float scale;
        public final float panX;
        public final float panY;

        public ZoomTransform(float scale, float panX, float panY) {
            this.scale = scale;
            this.panX = panX;
            this.panY = panY;
        }
    }

    /**
     * Clamps cast zoom scale into {@code [1.0, 6.0]} and normalized screen-fraction pan offsets
     * into {@code [-(scale - 1)/2, +(scale - 1)/2]} so panning reaches every corner cleanly
     * without ever sliding the zoomed photo or video off-screen.
     */
    public static ZoomTransform clampCastZoom(float rawScale, float rawPanX, float rawPanY) {
        if (Float.isNaN(rawScale) || Float.isInfinite(rawScale) || rawScale <= 1.01f) {
            return ZoomTransform.IDENTITY;
        }
        float scale = Math.max(ZoomTransform.MIN_SCALE, Math.min(ZoomTransform.MAX_SCALE, rawScale));
        float maxPan = Math.max(0.0f, (scale - 1.0f) * 0.5f);
        float px = (Float.isNaN(rawPanX) || Float.isInfinite(rawPanX)) ? 0.0f : rawPanX;
        float py = (Float.isNaN(rawPanY) || Float.isInfinite(rawPanY)) ? 0.0f : rawPanY;
        px = Math.max(-maxPan, Math.min(maxPan, px));
        py = Math.max(-maxPan, Math.min(maxPan, py));
        return new ZoomTransform(scale, px, py);
    }
}
