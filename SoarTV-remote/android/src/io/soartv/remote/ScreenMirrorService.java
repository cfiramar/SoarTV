package io.soartv.remote;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.WindowManager;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Low-latency native Android Screen &amp; Internal Audio Mirroring foreground service for SoarTV.
 *
 * <p><b>Why:</b> Lets Android phones (including Samsung Galaxy devices where system Google Cast
 * mirroring is restricted) mirror their full screen and internal app audio to any SoarTV display
 * over local Wi-Fi in 1 tap at up to 1080p60 with automatic portrait/landscape rotation.
 *
 * <p><b>What:</b> Captures the screen via {@link MediaProjection} + hardware H.264 {@link MediaCodec}
 * and internal media audio via {@link AudioPlaybackCaptureConfiguration} (API 29+), framing packets
 * with the {@code "STVM"} 16-byte binary header over LAN TCP port {@code 8486}.
 */
public final class ScreenMirrorService extends Service {
    public static final String ACTION_START = "io.soartv.remote.MIRROR_START";
    public static final String ACTION_STOP = "io.soartv.remote.MIRROR_STOP";
    public static final String ACTION_STATE_CHANGED = "io.soartv.remote.MIRROR_STATE";

    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";
    public static final String EXTRA_TV_HOST = "tvHost";
    public static final String EXTRA_TV_PORT = "tvPort";
    public static final String EXTRA_SESSION_TOKEN = "sessionToken";
    public static final String EXTRA_TV_NAME = "tvName";
    public static final String EXTRA_QUALITY = "quality";
    public static final String EXTRA_AUDIO = "audio";
    public static final String EXTRA_STATE = "state";
    public static final String EXTRA_MESSAGE = "message";

    private static final String CHANNEL_ID = "soartv_screen_mirror";
    private static final int NOTIF_ID = 8486;

    // Shared STVM binary wire protocol constants (matching PhoneMirrorProtocol.java on TV)
    private static final int MAGIC = 0x5354564D;
    private static final int TYPE_HELLO = 0x01;
    private static final int TYPE_VIDEO_CONFIG = 0x02;
    private static final int TYPE_VIDEO_DATA = 0x03;
    private static final int TYPE_AUDIO_CONFIG = 0x04;
    private static final int TYPE_AUDIO_DATA = 0x05;
    private static final int TYPE_ROTATION = 0x06;
    private static final int TYPE_BYE = 0x08;
    private static final int TYPE_ACK = 0x09;
    private static final int FLAG_KEYFRAME = 0x01;

    private static volatile boolean runningFlag = false;
    private static volatile String activeTvName = "";
    private static volatile String activeQuality = "1080p";
    private static volatile boolean activeAudio = true;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object socketWriteLock = new Object();

    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private MediaCodec encoder;
    private Surface encoderSurface;
    private AudioRecord audioRecord;
    private Socket socket;
    private DataOutputStream socketOut;
    private Thread videoThread;
    private Thread audioThread;

    private volatile boolean stopping = false;
    private volatile boolean streaming = false;
    private String tvHost = "";
    private int tvPort = 8486;
    private String sessionToken = "";
    private String tvName = "SoarTV";
    private String quality = "1080p";
    private boolean includeAudio = true;
    private int encodeW = 1080;
    private int encodeH = 1920;
    private int encodeDpi = 320;
    private int encodeFps = 60;
    private int encodeBitrate = 8_000_000;
    private long streamStartMs = 0L;

    public static boolean isMirrorRunning() {
        return runningFlag;
    }

    public static String getActiveStateJson() {
        return "{\"active\":" + runningFlag
                + ",\"tvName\":\"" + escapeJson(activeTvName) + "\""
                + ",\"quality\":\"" + escapeJson(activeQuality) + "\""
                + ",\"audio\":" + activeAudio + "}";
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopMirroringCleanly("Stopped");
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(intent.getAction())) {
            return START_NOT_STICKY;
        }

        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA);
        tvHost = safe(intent.getStringExtra(EXTRA_TV_HOST));
        tvPort = intent.getIntExtra(EXTRA_TV_PORT, 8486);
        sessionToken = safe(intent.getStringExtra(EXTRA_SESSION_TOKEN));
        tvName = safe(intent.getStringExtra(EXTRA_TV_NAME));
        if (tvName.isEmpty()) tvName = "SoarTV";
        quality = safe(intent.getStringExtra(EXTRA_QUALITY));
        if (quality.isEmpty()) quality = "1080p";
        includeAudio = intent.getBooleanExtra(EXTRA_AUDIO, true);

        if (resultData == null || tvHost.isEmpty() || sessionToken.isEmpty()) {
            broadcastState("error", "Missing TV mirror session details");
            stopSelf();
            return START_NOT_STICKY;
        }

        // Strict Android 10-15 requirement: enter foreground with mediaProjection type BEFORE getMediaProjection()
        startForegroundNotification();

        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) throw new IllegalStateException("MediaProjection unavailable");
            mediaProjection = mpm.getMediaProjection(resultCode, resultData);
            if (mediaProjection == null) throw new IllegalStateException("Screen capture permission denied");
            mediaProjection.registerCallback(projectionCallback, mainHandler);
        } catch (Throwable t) {
            broadcastState("error", "Could not start screen capture: " + t.getMessage());
            stopMirroringCleanly("");
            return START_NOT_STICKY;
        }

        stopping = false;
        runningFlag = true;
        activeTvName = tvName;
        activeQuality = quality;
        activeAudio = includeAudio;
        computeTargetDimensions();
        broadcastState("connecting", "Connecting to " + tvName + "...");

        videoThread = new Thread(this::runMirrorSession, "soartv-mirror-stream");
        videoThread.setDaemon(true);
        videoThread.start();
        return START_NOT_STICKY;
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (!streaming || stopping) return;
        int prevW = encodeW;
        int prevH = encodeH;
        computeTargetDimensions();
        if (encodeW != prevW || encodeH != prevH) {
            reconfigureEncoderForRotationAsync(encodeW, encodeH);
        }
    }

    @Override
    public void onDestroy() {
        stopMirroringCleanly("");
        super.onDestroy();
    }

    private final MediaProjection.Callback projectionCallback = new MediaProjection.Callback() {
        @Override
        public void onStop() {
            stopMirroringCleanly("Screen mirroring stopped");
        }
    };

    private void startForegroundNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "SoarTV Screen Mirroring", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Active phone screen mirroring to SoarTV");
            nm.createNotificationChannel(ch);
        }
        Intent stopIntent = new Intent(this, ScreenMirrorService.class).setAction(ACTION_STOP);
        int piFlags = Build.VERSION.SDK_INT >= 23
                ? (PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags);

        Intent openIntent = new Intent(this, RemoteAppActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 2, openIntent, piFlags);

        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        nb.setContentTitle("Mirroring to " + tvName)
                .setContentText("Tap Stop to end phone screen mirroring")
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setOngoing(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_pause, "Stop", stopPi).build());
        Notification notif = nb.build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    private void computeTargetDimensions() {
        DisplayMetrics dm = new DisplayMetrics();
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (wm != null && wm.getDefaultDisplay() != null) {
            wm.getDefaultDisplay().getRealMetrics(dm);
        } else {
            dm = getResources().getDisplayMetrics();
        }
        int rawW = Math.max(360, dm.widthPixels);
        int rawH = Math.max(360, dm.heightPixels);
        encodeDpi = Math.max(160, dm.densityDpi);

        int maxLongEdge = 1920;
        encodeFps = 60;
        encodeBitrate = 8_000_000;
        if ("720p".equalsIgnoreCase(quality)) {
            maxLongEdge = 1280;
            encodeFps = 60;
            encodeBitrate = 4_500_000;
        } else if ("smooth".equalsIgnoreCase(quality)) {
            maxLongEdge = 1280;
            encodeFps = 30;
            encodeBitrate = 2_500_000;
        }

        int longEdge = Math.max(rawW, rawH);
        float scale = longEdge > maxLongEdge ? ((float) maxLongEdge / (float) longEdge) : 1f;
        encodeW = align16(Math.round(rawW * scale));
        encodeH = align16(Math.round(rawH * scale));
    }

    private static int align16(int v) {
        return Math.max(320, ((v + 8) / 16) * 16);
    }

    private void runMirrorSession() {
        try {
            // Brief retry window while TV PhoneMirrorActivity binds TCP :8486
            Socket connected = null;
            IOException lastErr = null;
            for (int attempt = 0; attempt < 8 && !stopping; attempt++) {
                try {
                    Socket s = new Socket();
                    s.setTcpNoDelay(true);
                    s.connect(new InetSocketAddress(tvHost, tvPort), 1500);
                    connected = s;
                    break;
                } catch (IOException e) {
                    lastErr = e;
                    try { Thread.sleep(220L); } catch (InterruptedException ie) { break; }
                }
            }
            if (connected == null) {
                throw lastErr != null ? lastErr : new IOException("Could not connect to TV");
            }
            socket = connected;
            socketOut = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 65536));
            DataInputStream socketIn = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 4096));

            boolean canAudio = includeAudio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;

            String deviceName = Build.MODEL != null && !Build.MODEL.trim().isEmpty()
                    ? Build.MODEL.trim() : "Android Phone";
            String helloJson = "{\"token\":\"" + escapeJson(sessionToken) + "\""
                    + ",\"deviceName\":\"" + escapeJson(deviceName) + "\""
                    + ",\"platform\":\"android\""
                    + ",\"width\":" + encodeW
                    + ",\"height\":" + encodeH
                    + ",\"fps\":" + encodeFps
                    + ",\"audioEnabled\":" + canAudio + "}";
            writeFrame(TYPE_HELLO, 0, 0, 0, helloJson.getBytes(StandardCharsets.UTF_8));

            // Read TV ACK
            socket.setSoTimeout(5000);
            int magic = socketIn.readInt();
            int ackType = socketIn.readUnsignedByte();
            socketIn.readUnsignedByte();
            socketIn.readUnsignedShort();
            int ackLen = socketIn.readInt();
            socketIn.readInt();
            byte[] ackBuf = new byte[Math.max(0, Math.min(ackLen, 4096))];
            if (ackBuf.length > 0) socketIn.readFully(ackBuf);
            String ackStr = new String(ackBuf, StandardCharsets.UTF_8);
            if (magic != MAGIC || ackType != TYPE_ACK || !ackStr.contains("\"ok\":true")) {
                throw new IOException("TV rejected mirror session");
            }

            streamStartMs = System.currentTimeMillis();
            streaming = true;
            startVideoEncoderAndDisplay(encodeW, encodeH);
            if (canAudio) {
                startAudioCaptureThread();
            }
            broadcastState("active", "Mirroring to " + tvName);
            drainVideoEncoderLoop();
        } catch (Throwable t) {
            if (!stopping) {
                broadcastState("error", "Mirroring ended: " + (t.getMessage() != null ? t.getMessage() : "disconnected"));
            }
        } finally {
            stopMirroringCleanly("");
        }
    }

    private synchronized void startVideoEncoderAndDisplay(int width, int height) throws IOException {
        releaseVideoEncoderOnly();
        MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, encodeBitrate);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, encodeFps);
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
        if (Build.VERSION.SDK_INT >= 29) {
            fmt.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
        }
        MediaCodec enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        Surface surf = enc.createInputSurface();
        enc.start();

        VirtualDisplay vd = mediaProjection.createVirtualDisplay(
                "SoarTV-Mirror",
                width,
                height,
                encodeDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surf,
                null,
                mainHandler);
        encoder = enc;
        encoderSurface = surf;
        virtualDisplay = vd;
    }

    private void reconfigureEncoderForRotationAsync(final int newW, final int newH) {
        Thread t = new Thread(() -> {
            try {
                String rotJson = "{\"width\":" + newW + ",\"height\":" + newH + "}";
                writeFrame(TYPE_ROTATION, 0, 0, elapsedMs(), rotJson.getBytes(StandardCharsets.UTF_8));
                startVideoEncoderAndDisplay(newW, newH);
            } catch (IOException | RuntimeException ignored) {
            }
        }, "soartv-mirror-rotate");
        t.setDaemon(true);
        t.start();
    }

    private void drainVideoEncoderLoop() throws IOException {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (!stopping && streaming) {
            MediaCodec enc = encoder;
            if (enc == null) {
                try { Thread.sleep(20L); } catch (InterruptedException e) { break; }
                continue;
            }
            int outIdx;
            try {
                outIdx = enc.dequeueOutputBuffer(info, 25_000L);
            } catch (IllegalStateException e) {
                // Encoder is being recreated during orientation rotation
                try { Thread.sleep(20L); } catch (InterruptedException ie) { break; }
                continue;
            }
            if (outIdx >= 0) {
                try {
                    ByteBuffer buf = enc.getOutputBuffer(outIdx);
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset);
                        buf.limit(info.offset + info.size);
                        byte[] out = new byte[info.size];
                        buf.get(out);
                        boolean isConfig = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                        boolean isKey = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                        int type = isConfig ? TYPE_VIDEO_CONFIG : TYPE_VIDEO_DATA;
                        int flags = isKey ? FLAG_KEYFRAME : 0;
                        writeFrame(type, flags, 0, elapsedMs(), out);
                    }
                } finally {
                    try { enc.releaseOutputBuffer(outIdx, false); } catch (RuntimeException ignored) {}
                }
            }
        }
    }

    private void startAudioCaptureThread() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || mediaProjection == null) return;
        audioThread = new Thread(() -> {
            try {
                int sampleRate = 48000;
                int chMask = AudioFormat.CHANNEL_IN_STEREO;
                int minBuf = AudioRecord.getMinBufferSize(sampleRate, chMask, AudioFormat.ENCODING_PCM_16BIT);
                AudioPlaybackCaptureConfiguration cfg = new AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                        .addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                        .build();
                AudioFormat fmt = new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(chMask)
                        .build();
                AudioRecord rec = new AudioRecord.Builder()
                        .setAudioFormat(fmt)
                        .setBufferSizeInBytes(Math.max(minBuf * 2, 7680))
                        .setAudioPlaybackCaptureConfig(cfg)
                        .build();
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                    rec.release();
                    return;
                }
                audioRecord = rec;
                String acJson = "{\"sampleRate\":" + sampleRate + ",\"channels\":2,\"bitsPerSample\":16}";
                writeFrame(TYPE_AUDIO_CONFIG, 0, 0, elapsedMs(), acJson.getBytes(StandardCharsets.UTF_8));
                rec.startRecording();
                byte[] pcm = new byte[3840]; // 20ms stereo 48kHz 16-bit
                while (!stopping && streaming) {
                    int n = rec.read(pcm, 0, pcm.length);
                    if (n > 0) {
                        byte[] chunk = (n == pcm.length) ? pcm : java.util.Arrays.copyOf(pcm, n);
                        writeFrame(TYPE_AUDIO_DATA, 0, 0, elapsedMs(), chunk);
                    }
                }
            } catch (Throwable ignored) {
            }
        }, "soartv-mirror-audio");
        audioThread.setDaemon(true);
        audioThread.start();
    }

    private void writeFrame(int type, int flags, int extra, int tsMs, byte[] payload) throws IOException {
        synchronized (socketWriteLock) {
            DataOutputStream out = socketOut;
            if (out == null) throw new IOException("Mirror socket closed");
            byte[] data = payload == null ? new byte[0] : payload;
            out.writeInt(MAGIC);
            out.writeByte(type & 0xFF);
            out.writeByte(flags & 0xFF);
            out.writeShort(extra & 0xFFFF);
            out.writeInt(data.length);
            out.writeInt(tsMs);
            if (data.length > 0) out.write(data);
            out.flush();
        }
    }

    private int elapsedMs() {
        return (int) Math.max(0L, System.currentTimeMillis() - streamStartMs);
    }

    private synchronized void releaseVideoEncoderOnly() {
        if (virtualDisplay != null) {
            try { virtualDisplay.release(); } catch (RuntimeException ignored) {}
            virtualDisplay = null;
        }
        if (encoder != null) {
            try { encoder.stop(); } catch (RuntimeException ignored) {}
            try { encoder.release(); } catch (RuntimeException ignored) {}
            encoder = null;
        }
        if (encoderSurface != null) {
            try { encoderSurface.release(); } catch (RuntimeException ignored) {}
            encoderSurface = null;
        }
    }

    private void stopMirroringCleanly(String reason) {
        if (stopping) return;
        stopping = true;
        streaming = false;
        runningFlag = false;
        activeTvName = "";
        try {
            if (socketOut != null) {
                writeFrame(TYPE_BYE, 0, 0, elapsedMs(), new byte[0]);
            }
        } catch (IOException | RuntimeException ignored) {
        }
        if (audioRecord != null) {
            try { audioRecord.stop(); } catch (RuntimeException ignored) {}
            try { audioRecord.release(); } catch (RuntimeException ignored) {}
            audioRecord = null;
        }
        releaseVideoEncoderOnly();
        if (mediaProjection != null) {
            try { mediaProjection.unregisterCallback(projectionCallback); } catch (RuntimeException ignored) {}
            try { mediaProjection.stop(); } catch (RuntimeException ignored) {}
            mediaProjection = null;
        }
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) {}
            socket = null;
        }
        socketOut = null;
        if (reason != null && !reason.isEmpty()) {
            broadcastState("stopped", reason);
        } else {
            broadcastState("stopped", "");
        }
        try {
            stopForeground(true);
        } catch (RuntimeException ignored) {
        }
        stopSelf();
    }

    private void broadcastState(String state, String message) {
        try {
            Intent i = new Intent(ACTION_STATE_CHANGED)
                    .setPackage(getPackageName())
                    .putExtra(EXTRA_STATE, state)
                    .putExtra(EXTRA_MESSAGE, message == null ? "" : message)
                    .putExtra(EXTRA_TV_NAME, tvName);
            sendBroadcast(i);
        } catch (RuntimeException ignored) {
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "").replace("\r", "");
    }
}
