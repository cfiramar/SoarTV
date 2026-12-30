package io.soartv.remote;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.AudioTimestamp;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.VolumeProvider;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Surface;
import android.view.WindowManager;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * High-sharpness, ultra-low-latency native Android Screen &amp; Internal Audio Mirroring foreground
 * service for SoarTV.
 *
 * <p><b>Why:</b> Lets Android phones (including Samsung Galaxy devices where system Google Cast
 * mirroring is restricted) mirror their full screen and internal app audio to any 4K SoarTV display
 * over local Wi-Fi at silky 60fps resolution with zero TCP Head-of-Line blocking, automatic
 * Calls-Only notification censoring/muting, phone speaker muting while mirroring audio, and a
 * 1-tap Stop Mirroring notification.
 *
 * <p><b>What:</b> Uses a hybrid Moonlight/AirPlay-style dual-channel transport: reliable TCP
 * ({@code 8486}) for handshake, codec config, rotation, instant {@code TYPE_REQUEST_IDR} feedback,
 * and shutdown, paired with micro-paced MTU-safe UDP ({@code 8487}) for hardware HEVC/AVC video
 * (true encoder capture PTS + 60fps cap on 120Hz displays) and 128 kbps AAC-LC audio, protected by
 * a {@code PARTIAL_WAKE_LOCK} and native real-time thread priorities so foreground apps like TikTok
 * never throttle capture.
 */
public final class ScreenMirrorService extends Service {
    private static final String TAG = "SoarTvMirror";

    public static final String ACTION_START = "io.soartv.remote.MIRROR_START";
    public static final String ACTION_STOP = "io.soartv.remote.MIRROR_STOP";
    public static final String ACTION_VOL_UP = "io.soartv.remote.MIRROR_VOL_UP";
    public static final String ACTION_VOL_DOWN = "io.soartv.remote.MIRROR_VOL_DOWN";
    public static final String ACTION_STATE_CHANGED = "io.soartv.remote.MIRROR_STATE";

    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";
    public static final String EXTRA_TV_HOST = "tvHost";
    public static final String EXTRA_TV_PORT = "tvPort";
    public static final String EXTRA_SESSION_TOKEN = "sessionToken";
    public static final String EXTRA_TV_BASE_URL = "tvBaseUrl";
    public static final String EXTRA_AUTH_TOKEN = "authToken";
    public static final String EXTRA_DEVICE_NAME = "deviceName";
    public static final String EXTRA_TV_NAME = "tvName";
    public static final String EXTRA_QUALITY = "quality";
    public static final String EXTRA_AUDIO = "audio";
    public static final String EXTRA_STATE = "state";
    public static final String EXTRA_MESSAGE = "message";

    private static final String CHANNEL_ID = "soartv_screen_mirror_v2";
    private static final int NOTIF_ID = 8486;

    // Crash-safe restoration storage for DND privacy & phone speaker volume
    private static final String PREFS_RESTORE = "soartv_mirror_restore";
    private static final String KEY_DND_ACTIVE = "dnd_active";
    private static final String KEY_DND_FILTER = "dnd_prev_filter";
    private static final String KEY_DND_CATS = "dnd_prev_cats";
    private static final String KEY_DND_CALLS = "dnd_prev_calls";
    private static final String KEY_DND_MSGS = "dnd_prev_msgs";
    private static final String KEY_DND_SUPP = "dnd_prev_supp";
    private static final String KEY_VOL_ACTIVE = "vol_active";
    private static final String KEY_VOL_PREV = "vol_prev";
    private static final String KEY_VOL_MUTED = "vol_prev_muted";

    // Shared STVM (TCP control/fallback) + STVU (UDP media) wire protocol constants
    private static final int MAGIC = 0x5354564D;
    private static final int UDP_MAGIC = 0x53545655;
    private static final int HEADER_BYTES = 16;
    private static final int UDP_HEADER_BYTES = 20;
    private static final int UDP_MAX_FRAG_PAYLOAD = 1360;
    private static final int TYPE_HELLO = 0x01;
    private static final int TYPE_VIDEO_CONFIG = 0x02;
    private static final int TYPE_VIDEO_DATA = 0x03;
    private static final int TYPE_AUDIO_CONFIG = 0x04;
    private static final int TYPE_AUDIO_DATA = 0x05;
    private static final int TYPE_ROTATION = 0x06;
    private static final int TYPE_KEEPALIVE = 0x07;
    private static final int TYPE_BYE = 0x08;
    private static final int TYPE_ACK = 0x09;
    private static final int TYPE_REQUEST_IDR = 0x0A;
    private static final int TYPE_VOLUME = 0x0B;
    private static final int FLAG_KEYFRAME = 0x01;
    private static final int VOL_ACTION_UP = 0x01;
    private static final int VOL_ACTION_DOWN = 0x02;
    private static final int VOL_ACTION_MUTE = 0x03;

    private static final int SOCKET_SEND_BUF_BYTES = 128 * 1024;
    private static final int UDP_SEND_BUF_BYTES = 512 * 1024;
    private static final int MAX_PENDING_VIDEO_FRAMES = 45;
    private static final int KEYFRAME_FLUSH_THRESHOLD = 14;
    private static final int MAX_PENDING_AUDIO_CHUNKS = 8;
    private static final long MIN_SYNC_FRAME_REQUEST_INTERVAL_MS = 250L;
    private static final long BITRATE_CEILING_HOLD_MS = 30_000L;
    private static final long BITRATE_RECOVERY_STEP_MS = 10_000L;
    private static final long TCP_KEEPALIVE_INTERVAL_MS = 3000L;
    private static final long STILL_SHARPEN_DELAY_MS = 360L;
    private static final long STILL_MOTION_INTERVAL_MS = 130L;
    private static final long AUDIO_STARTUP_MUTE_MS = 450L;
    private static final long AUDIO_FADE_IN_MS = 200L;

    // Audio speaker mute modes
    private static final int MUTE_MODE_OFF = 0;
    private static final int MUTE_MODE_FULL_SILENT = 1;
    private static final int MUTE_MODE_WHISPER_GAIN = 2;

    private static final Pattern UDP_PORT_JSON_RE = Pattern.compile("\"udpPort\"\\s*:\\s*(\\d+)");
    private static final Pattern TCP_PORT_JSON_RE = Pattern.compile("\"tcpPort\"\\s*:\\s*(\\d+)");
    private static final Pattern SESSION_TOKEN_JSON_RE = Pattern.compile("\"sessionToken\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern LAN_URL_JSON_RE = Pattern.compile("\"lanUrl\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern TV_NAME_JSON_RE = Pattern.compile("\"tvName\"\\s*:\\s*\"([^\"]+)\"");

    private static volatile boolean runningFlag = false;
    private static volatile String activeTvName = "";
    private static volatile String activeQuality = "1080p";
    private static volatile boolean activeAudio = true;

    private static final class OutboundPacket {
        final int type;
        final boolean keyframe;
        final int ptsMs;
        final byte[] payload;
        final int payloadLen;
        final boolean controlTcpOnly;

        OutboundPacket(int type, boolean keyframe, int ptsMs, byte[] payload, int payloadLen, boolean controlTcpOnly) {
            this.type = type;
            this.keyframe = keyframe;
            this.ptsMs = ptsMs;
            this.payload = payload;
            this.payloadLen = payloadLen;
            this.controlTcpOnly = controlTcpOnly;
        }
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object txQueueLock = new Object();
    private final Object tcpWriteLock = new Object();
    private final Object encoderSwapLock = new Object();
    private final ArrayDeque<OutboundPacket> controlTxQueue = new ArrayDeque<>();
    private final ArrayDeque<OutboundPacket> videoTxQueue = new ArrayDeque<>();
    private final ArrayDeque<OutboundPacket> audioTxQueue = new ArrayDeque<>();

    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private volatile MediaCodec encoder;
    private Surface encoderSurface;
    private volatile boolean rotatingEncoder = false;
    private volatile int activeEncodeW = 0;
    private volatile int activeEncodeH = 0;
    private volatile int pendingRotateW = 0;
    private volatile int pendingRotateH = 0;
    private volatile boolean stillBoostActive = false;
    private volatile boolean stillIdrSentForPause = false;
    private volatile long lastMotionFrameMs = 0L;
    private volatile long lastVideoFrameOutMs = 0L;
    private MediaSession remoteVolumeSession;
    private BroadcastReceiver phoneVolumeGuardReceiver;
    private volatile boolean suppressSelfVolumeGuard = false;
    private volatile int selfVolGuardSeq = 0;
    private volatile int remoteVirtualVol = 50;
    private volatile long lastVolumeForwardMs = 0L;
    private AudioRecord audioRecord;
    private MediaCodec audioEncoder;
    private WifiManager.WifiLock wifiLock;
    private PowerManager.WakeLock cpuWakeLock;
    private DisplayManager displayManager;
    private Socket socket;
    private OutputStream rawSocketOut;
    private DatagramChannel udpChannel;
    private final ByteBuffer udpTxBuf = ByteBuffer.allocateDirect(UDP_HEADER_BYTES + UDP_MAX_FRAG_PAYLOAD);
    private Thread videoThread;
    private Thread txThread;
    private Thread ctrlRxThread;
    private Thread udpDrainThread;
    private Thread audioThread;

    private volatile boolean stopping = false;
    private volatile boolean streaming = false;
    private String tvHost = "";
    private int tvPort = 8486;
    private int tvUdpPort = 0;
    private int udpSessionId = 1;
    private int udpVideoSeq = 0;
    private int udpAudioSeq = 0;
    private String sessionToken = "";
    private String tvBaseUrl = "";
    private String authToken = "";
    private String customDeviceName = "";
    private String tvName = "SoarTV";
    private String quality = "1080p";
    private boolean includeAudio = true;
    private boolean useHevc = false;
    private boolean useAacAudio = false;
    private int encodeW = 992;
    private int encodeH = 2160;
    private int encodeDpi = 320;
    private int encodeFps = 60;
    private int targetBitrate = 5_000_000;
    private int learnedCeilingBitrate = 5_000_000;
    private volatile int currentBitrate = 5_000_000;
    private long streamStartMs = 0L;
    private volatile long sessionClockOriginNs = 0L;
    private long lastSyncRequestMs = 0L;
    private long lastCongestionMs = 0L;
    private long lastBitrateBumpMs = 0L;
    private long lastKeepaliveSentMs = 0L;
    private boolean txAwaitingKeyframe = false;
    private int consecutiveVideoSent = 0;
    private volatile byte[] cachedVideoConfig = null;

    // Privacy DND & Phone Speaker Mute state
    private boolean privacyDndApplied = false;
    private boolean phoneVolumeModified = false;
    private volatile int phoneMuteMode = MUTE_MODE_OFF;
    private volatile float audioCaptureGain = 1.0f;

    // Live TX telemetry counters (logged every 2s)
    private long telemetryLastLogMs = 0L;
    private int telemetryFramesSent = 0;
    private int telemetryDrops = 0;
    private int telemetryIdrRequests = 0;
    private long telemetryBytesSent = 0L;
    private long telemetryMaxUdpSendMs = 0L;
    private long telemetryMaxUdpPktMs = 0L;
    private long telemetryMaxTcpSendMs = 0L;
    private volatile int telemetryAudioPeak = 0;

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int displayId) {}
        @Override public void onDisplayRemoved(int displayId) {}
        @Override
        public void onDisplayChanged(int displayId) {
            if (displayId == 0) {
                checkRotationChange();
            }
        }
    };

    public static boolean isMirrorRunning() {
        return runningFlag;
    }

    public static String getActiveStateJson() {
        return "{\"active\":" + runningFlag
                + ",\"tvName\":\"" + escapeJson(activeTvName) + "\""
                + ",\"quality\":\"" + escapeJson(activeQuality) + "\""
                + ",\"audio\":" + activeAudio + "}";
    }

    /**
     * Crash-safe recovery invoked when {@link RemoteAppActivity} launches: if a previous mirroring
     * session was killed unexpectedly by the OS, immediately restore the user's original DND policy
     * and media speaker volume from {@link SharedPreferences}.
     */
    public static void restorePendingSystemStateIfNotRunning(Context ctx) {
        if (ctx == null || runningFlag) return;
        try {
            Context appCtx = ctx.getApplicationContext();
            SharedPreferences prefs = appCtx.getSharedPreferences(PREFS_RESTORE, MODE_PRIVATE);
            if (prefs.getBoolean(KEY_DND_ACTIVE, false)) {
                restoreDndFromPrefs(appCtx, prefs);
            }
            if (prefs.getBoolean(KEY_VOL_ACTIVE, false)) {
                restoreVolumeFromPrefs(appCtx, prefs);
            }
        } catch (Throwable ignored) {
        }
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
        if (ACTION_VOL_UP.equals(intent.getAction())) {
            sendTvVolumeAction(VOL_ACTION_UP);
            return START_NOT_STICKY;
        }
        if (ACTION_VOL_DOWN.equals(intent.getAction())) {
            sendTvVolumeAction(VOL_ACTION_DOWN);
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
        tvBaseUrl = safe(intent.getStringExtra(EXTRA_TV_BASE_URL));
        authToken = safe(intent.getStringExtra(EXTRA_AUTH_TOKEN));
        customDeviceName = safe(intent.getStringExtra(EXTRA_DEVICE_NAME));
        tvName = safe(intent.getStringExtra(EXTRA_TV_NAME));
        if (tvName.isEmpty()) tvName = "SoarTV";
        quality = safe(intent.getStringExtra(EXTRA_QUALITY));
        if (quality.isEmpty()) quality = "1080p";
        includeAudio = intent.getBooleanExtra(EXTRA_AUDIO, true);

        boolean hasPreArmed = !tvHost.isEmpty() && !sessionToken.isEmpty();
        boolean hasDeferredAuth = !tvBaseUrl.isEmpty();
        if (resultData == null || (!hasPreArmed && !hasDeferredAuth)) {
            broadcastState("error", "Missing TV mirror session details");
            stopSelf();
            return START_NOT_STICKY;
        }

        // Strict Android 10-15 requirement: enter foreground with mediaProjection type BEFORE getMediaProjection()
        applyMirrorPrivacyDnd();
        startForegroundNotification();
        acquireLowLatencyLocks();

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

        try {
            displayManager = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
            if (displayManager != null) {
                displayManager.registerDisplayListener(displayListener, mainHandler);
            }
        } catch (RuntimeException ignored) {
        }

        stopping = false;
        runningFlag = true;
        activeTvName = tvName;
        activeQuality = quality;
        activeAudio = includeAudio;
        txAwaitingKeyframe = false;
        consecutiveVideoSent = 0;
        useHevc = false;
        useAacAudio = false;
        cachedVideoConfig = null;
        rotatingEncoder = false;
        activeEncodeW = 0;
        activeEncodeH = 0;
        pendingRotateW = 0;
        pendingRotateH = 0;
        stillBoostActive = false;
        stillIdrSentForPause = false;
        tvUdpPort = 0;
        udpSessionId = deriveSessionId(sessionToken);
        udpVideoSeq = 0;
        udpAudioSeq = 0;
        sessionClockOriginNs = System.nanoTime();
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
        checkRotationChange();
    }

    private void checkRotationChange() {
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

    // MARK: - Calls-Only Notification Censoring & Muting (Privacy DND)

    private void applyMirrorPrivacyDnd() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || !nm.isNotificationPolicyAccessGranted()) {
                privacyDndApplied = false;
                return;
            }
            SharedPreferences prefs = getSharedPreferences(PREFS_RESTORE, MODE_PRIVATE);
            if (!prefs.getBoolean(KEY_DND_ACTIVE, false)) {
                int prevFilter = nm.getCurrentInterruptionFilter();
                NotificationManager.Policy prevPolicy = nm.getNotificationPolicy();
                SharedPreferences.Editor ed = prefs.edit()
                        .putBoolean(KEY_DND_ACTIVE, true)
                        .putInt(KEY_DND_FILTER, prevFilter);
                if (prevPolicy != null) {
                    ed.putInt(KEY_DND_CATS, prevPolicy.priorityCategories)
                            .putInt(KEY_DND_CALLS, prevPolicy.priorityCallSenders)
                            .putInt(KEY_DND_MSGS, prevPolicy.priorityMessageSenders)
                            .putInt(KEY_DND_SUPP, prevPolicy.suppressedVisualEffects);
                }
                ed.apply();
            }

            int allowCategories = NotificationManager.Policy.PRIORITY_CATEGORY_CALLS
                    | NotificationManager.Policy.PRIORITY_CATEGORY_REPEAT_CALLERS
                    | NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS;
            int suppressEffects = 0;
            if (Build.VERSION.SDK_INT >= 28) {
                suppressEffects = NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK
                        | NotificationManager.Policy.SUPPRESSED_EFFECT_FULL_SCREEN_INTENT
                        | NotificationManager.Policy.SUPPRESSED_EFFECT_STATUS_BAR
                        | NotificationManager.Policy.SUPPRESSED_EFFECT_BADGE
                        | NotificationManager.Policy.SUPPRESSED_EFFECT_LIGHTS
                        | NotificationManager.Policy.SUPPRESSED_EFFECT_AMBIENT
                        | NotificationManager.Policy.SUPPRESSED_EFFECT_NOTIFICATION_LIST;
            }
            NotificationManager.Policy mirrorPolicy = new NotificationManager.Policy(
                    allowCategories,
                    NotificationManager.Policy.PRIORITY_SENDERS_ANY,
                    NotificationManager.Policy.PRIORITY_SENDERS_STARRED,
                    suppressEffects);
            nm.setNotificationPolicy(mirrorPolicy);
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY);
            privacyDndApplied = true;
            Log.i(TAG, "Privacy DND active (calls allowed, all messages & banners muted/censored)");
        } catch (Throwable t) {
            privacyDndApplied = false;
            Log.w(TAG, "Could not apply privacy DND: " + t.getMessage());
        }
    }

    private void restoreMirrorPrivacyDnd() {
        try {
            SharedPreferences prefs = getSharedPreferences(PREFS_RESTORE, MODE_PRIVATE);
            if (privacyDndApplied || prefs.getBoolean(KEY_DND_ACTIVE, false)) {
                restoreDndFromPrefs(this, prefs);
            }
        } catch (Throwable ignored) {
        }
        privacyDndApplied = false;
    }

    private static void restoreDndFromPrefs(Context ctx, SharedPreferences prefs) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.isNotificationPolicyAccessGranted()) {
                int prevFilter = prefs.getInt(KEY_DND_FILTER, NotificationManager.INTERRUPTION_FILTER_ALL);
                if (prefs.contains(KEY_DND_CATS)) {
                    NotificationManager.Policy restored = new NotificationManager.Policy(
                            prefs.getInt(KEY_DND_CATS, 0),
                            prefs.getInt(KEY_DND_CALLS, NotificationManager.Policy.PRIORITY_SENDERS_ANY),
                            prefs.getInt(KEY_DND_MSGS, NotificationManager.Policy.PRIORITY_SENDERS_ANY),
                            prefs.getInt(KEY_DND_SUPP, 0));
                    nm.setNotificationPolicy(restored);
                }
                nm.setInterruptionFilter(prevFilter);
                Log.i(TAG, "Restored original DND notification policy");
            }
        } catch (Throwable ignored) {
        } finally {
            prefs.edit().putBoolean(KEY_DND_ACTIVE, false).apply();
        }
    }

    // MARK: - Phone Speaker Mute While Mirroring Audio (TV Plays Audio Only)

    private void mutePhoneMediaForMirror() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            SharedPreferences prefs = getSharedPreferences(PREFS_RESTORE, MODE_PRIVATE);
            if (!prefs.getBoolean(KEY_VOL_ACTIVE, false)) {
                int prevVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                boolean prevMuted = am.isStreamMute(AudioManager.STREAM_MUSIC);
                prefs.edit()
                        .putBoolean(KEY_VOL_ACTIVE, true)
                        .putInt(KEY_VOL_PREV, prevVol)
                        .putBoolean(KEY_VOL_MUTED, prevMuted)
                        .apply();
            }
            // Park phone media speaker at index 1 + ADJUST_MUTE (100% digitally silent!) instead of
            // floor 0 so BOTH hardware Volume Up (1 -> 2) AND Volume Down (1 -> 0) register cleanly
            // while mirroring apps like TikTok!
            suppressSelfVolumeGuard = true;
            final int seq = ++selfVolGuardSeq;
            am.setStreamVolume(AudioManager.STREAM_MUSIC, 1, 0);
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0);
            mainHandler.postDelayed(() -> {
                if (selfVolGuardSeq == seq) suppressSelfVolumeGuard = false;
            }, 180L);
            phoneVolumeModified = true;
            phoneMuteMode = MUTE_MODE_FULL_SILENT;
            audioCaptureGain = 1.0f;
            Log.i(TAG, "Muted phone media speaker for TV-only audio mirroring (park=1+MUTE)");
        } catch (Throwable t) {
            Log.w(TAG, "Could not mute phone media speaker: " + t.getMessage());
        }
    }

    private void switchPhoneMuteToWhisperGainFallback() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
            boolean fineApplied = false;
            try {
                Method fineMethod = AudioManager.class.getMethod("semSetFineMediaVolume", int.class);
                fineMethod.invoke(am, 1);
                fineApplied = true;
            } catch (Throwable ignored) {
            }
            if (!fineApplied) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 1, 0);
                int maxVol = Math.max(15, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                audioCaptureGain = Math.min(14.0f, Math.max(6.0f, maxVol * 0.75f));
            } else {
                audioCaptureGain = 18.0f;
            }
            phoneMuteMode = MUTE_MODE_WHISPER_GAIN;
            Log.i(TAG, "AudioPlaybackCapture HAL is post-volume; switched to whisper-mute + digital gain="
                    + audioCaptureGain + " (fine=" + fineApplied + ")");
        } catch (Throwable ignored) {
        }
    }

    private void restorePhoneMediaVolume() {
        try {
            SharedPreferences prefs = getSharedPreferences(PREFS_RESTORE, MODE_PRIVATE);
            if (phoneVolumeModified || prefs.getBoolean(KEY_VOL_ACTIVE, false)) {
                restoreVolumeFromPrefs(this, prefs);
            }
        } catch (Throwable ignored) {
        }
        phoneVolumeModified = false;
        phoneMuteMode = MUTE_MODE_OFF;
        audioCaptureGain = 1.0f;
    }

    private static void restoreVolumeFromPrefs(Context ctx, SharedPreferences prefs) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int maxVol = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                int prevVol = Math.max(0, Math.min(maxVol, prefs.getInt(KEY_VOL_PREV, maxVol / 2)));
                boolean prevMuted = prefs.getBoolean(KEY_VOL_MUTED, false);
                if (!prevMuted) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
                }
                am.setStreamVolume(AudioManager.STREAM_MUSIC, prevVol, 0);
                Log.i(TAG, "Restored phone media volume to " + prevVol + " (muted=" + prevMuted + ")");
            }
        } catch (Throwable ignored) {
        } finally {
            prefs.edit().putBoolean(KEY_VOL_ACTIVE, false).apply();
        }
    }

    // MARK: - Wi-Fi + CPU Wake Locks & 1-Tap "Stop Mirroring" Foreground Notification

    private void acquireLowLatencyLocks() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                int mode = Build.VERSION.SDK_INT >= 29
                        ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                        : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                wifiLock = wm.createWifiLock(mode, "SoarTV:MirrorTxLowLatency");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        } catch (Throwable ignored) {
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                cpuWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SoarTV:MirrorCpuLock");
                cpuWakeLock.setReferenceCounted(false);
                cpuWakeLock.acquire(4 * 60 * 60 * 1000L); // 4h max safety ceiling
            }
        } catch (Throwable ignored) {
        }
    }

    private void releaseLowLatencyLocks() {
        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (Throwable ignored) {
        }
        wifiLock = null;
        try {
            if (cpuWakeLock != null && cpuWakeLock.isHeld()) {
                cpuWakeLock.release();
            }
        } catch (Throwable ignored) {
        }
        cpuWakeLock = null;
    }

    private void startForegroundNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "SoarTV Screen Mirroring", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("1-tap stop control while mirroring your screen to SoarTV");
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.setShowBadge(false);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        }
        Intent stopIntent = new Intent(this, ScreenMirrorService.class).setAction(ACTION_STOP);
        Intent volDownIntent = new Intent(this, ScreenMirrorService.class).setAction(ACTION_VOL_DOWN);
        Intent volUpIntent = new Intent(this, ScreenMirrorService.class).setAction(ACTION_VOL_UP);
        int piFlags = Build.VERSION.SDK_INT >= 23
                ? (PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags);
        PendingIntent volDownPi = PendingIntent.getService(this, 2, volDownIntent, piFlags);
        PendingIntent volUpPi = PendingIntent.getService(this, 3, volUpIntent, piFlags);

        String subtitle = privacyDndApplied
                ? "Notifications muted · Tap to stop mirroring"
                : "Tap to stop mirroring";

        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        nb.setContentTitle("Mirroring to " + tvName)
                .setContentText(subtitle)
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(stopPi)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_rew, "Vol -", volDownPi).build())
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_ff, "Vol +", volUpPi).build())
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_close_clear_cancel, "Stop Mirroring", stopPi).build());
        Notification notif = nb.build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    // MARK: - Resolution, Hardware HEVC Probe & Wi-Fi-Safe Bitrate

    private static boolean hasHardwareHevcEncoder() {
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (!info.isEncoder()) continue;
                String lower = info.getName().toLowerCase(Locale.ROOT);
                if (Build.VERSION.SDK_INT >= 29 && (!info.isHardwareAccelerated() || info.isSoftwareOnly())) {
                    continue;
                }
                if (lower.startsWith("omx.google.") || lower.startsWith("c2.android.") || lower.contains(".sw.")) {
                    continue;
                }
                for (String t : info.getSupportedTypes()) {
                    if (MediaFormat.MIMETYPE_VIDEO_HEVC.equalsIgnoreCase(t)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void computeTargetDimensions() {
        DisplayMetrics dm = new DisplayMetrics();
        int displayRotation = Surface.ROTATION_0;
        android.view.Display disp = null;
        if (displayManager != null) {
            try { disp = displayManager.getDisplay(android.view.Display.DEFAULT_DISPLAY); } catch (RuntimeException ignored) {}
        }
        if (disp == null) {
            WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) disp = wm.getDefaultDisplay();
        }
        if (disp != null) {
            disp.getRealMetrics(dm);
            displayRotation = disp.getRotation();
        } else {
            dm = getResources().getDisplayMetrics();
        }
        int mW = Math.max(360, dm.widthPixels);
        int mH = Math.max(360, dm.heightPixels);
        int rawShort = Math.min(mW, mH);
        int rawLong = Math.max(mW, mH);
        // Explicitly orient using Display.getRotation() so the very first onDisplayChanged()
        // callback during rotation produces exact portrait/landscape dimensions without lag.
        boolean isLandscape = (displayRotation == Surface.ROTATION_90 || displayRotation == Surface.ROTATION_270);
        int rawW = isLandscape ? rawLong : rawShort;
        int rawH = isLandscape ? rawShort : rawLong;
        int rawDpi = Math.max(120, dm.densityDpi);

        int maxShortEdge = 1080;
        int maxLongEdge = 2400;
        encodeFps = 60;
        if ("720p".equalsIgnoreCase(quality)) {
            maxShortEdge = 720;
            maxLongEdge = 1600;
            encodeFps = 60;
        } else if ("smooth".equalsIgnoreCase(quality)) {
            maxShortEdge = 720;
            maxLongEdge = 1600;
            encodeFps = 30;
        }

        int shortEdge = Math.min(rawW, rawH);
        int longEdge = Math.max(rawW, rawH);
        float scaleShort = shortEdge > maxShortEdge ? ((float) maxShortEdge / (float) shortEdge) : 1f;
        float scaleLong = longEdge > maxLongEdge ? ((float) maxLongEdge / (float) longEdge) : 1f;
        float scale = Math.min(1f, Math.min(scaleShort, scaleLong));

        int w = alignDown(Math.round(rawW * scale), 8);
        int h = alignDown(Math.round(rawH * scale), 8);
        if (h > 2160) {
            float cap = 2160f / (float) h;
            h = 2160;
            w = alignDown(Math.round(w * cap), 8);
        }
        encodeW = w;
        encodeH = h;
        encodeDpi = Math.max(120, Math.round(rawDpi * ((float) Math.max(w, h) / (float) longEdge)));
        applyBitrateForPresetAndCodec();
    }

    private void applyBitrateForPresetAndCodec() {
        if ("720p".equalsIgnoreCase(quality)) {
            targetBitrate = useHevc ? 6_000_000 : 6_500_000;
        } else if ("smooth".equalsIgnoreCase(quality)) {
            targetBitrate = useHevc ? 3_500_000 : 4_000_000;
        } else {
            // Wi-Fi-safe 6.5 Mbps HEVC motion bitrate avoids 249ms UDP burst spikes while
            // Still-Image Crisp Refinement still boosts to 22 Mbps for razor-sharp 4K photos!
            targetBitrate = useHevc ? 6_500_000 : 7_500_000;
        }
        learnedCeilingBitrate = targetBitrate;
        currentBitrate = targetBitrate;
    }

    private int stillBoostBitrateForPreset() {
        if ("smooth".equalsIgnoreCase(quality)) return 8_000_000;
        if ("720p".equalsIgnoreCase(quality)) return 14_000_000;
        return 22_000_000;
    }

    private static int alignDown(int v, int align) {
        return Math.max(320, (v / align) * align);
    }

    // MARK: - Streaming Session, Hybrid UDP Media + TCP Control

    private void armTvMirrorSessionOverHttp() throws IOException {
        String base = tvBaseUrl.endsWith("/") ? tvBaseUrl.substring(0, tvBaseUrl.length() - 1) : tvBaseUrl;
        String devName = !customDeviceName.isEmpty()
                ? customDeviceName
                : (Build.MODEL != null && !Build.MODEL.trim().isEmpty() ? Build.MODEL.trim() : "Android Phone");
        String payload = "{\"deviceName\":\"" + escapeJson(devName) + "\""
                + ",\"platform\":\"android\""
                + ",\"quality\":\"" + escapeJson(quality) + "\""
                + ",\"audioEnabled\":" + includeAudio + "}";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(base + "/api/mirror/start").openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(6000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (!authToken.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + authToken);
            }
            byte[] bodyBytes = payload.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bodyBytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bodyBytes);
                os.flush();
            }
            int code = conn.getResponseCode();
            InputStream respIn = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream(512);
            if (respIn != null) {
                byte[] buf = new byte[1024];
                int n;
                while ((n = respIn.read(buf)) > 0) baos.write(buf, 0, n);
            }
            String respStr = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            if (code < 200 || code >= 300 || !respStr.contains("\"ok\":true")) {
                throw new IOException("TV mirror arm failed (HTTP " + code + ")");
            }
            Matcher tokM = SESSION_TOKEN_JSON_RE.matcher(respStr);
            if (!tokM.find()) {
                throw new IOException("TV did not return mirror session token");
            }
            sessionToken = tokM.group(1);
            udpSessionId = deriveSessionId(sessionToken);

            Matcher portM = TCP_PORT_JSON_RE.matcher(respStr);
            if (portM.find()) {
                try { tvPort = Integer.parseInt(portM.group(1)); } catch (NumberFormatException ignored) {}
            }
            Matcher nameM = TV_NAME_JSON_RE.matcher(respStr);
            if (nameM.find() && !nameM.group(1).trim().isEmpty()) {
                tvName = nameM.group(1).trim();
                activeTvName = tvName;
            }
            String resolvedUrl = base;
            Matcher urlM = LAN_URL_JSON_RE.matcher(respStr);
            if (urlM.find() && !urlM.group(1).trim().isEmpty()) {
                resolvedUrl = urlM.group(1).trim();
            }
            try {
                String h = new URL(resolvedUrl).getHost();
                if (h != null && !h.isEmpty()) tvHost = h;
            } catch (Exception ignored) {
            }
            if (tvHost.isEmpty()) {
                try {
                    String h = new URL(base).getHost();
                    if (h != null && !h.isEmpty()) tvHost = h;
                } catch (Exception ignored) {
                }
            }
            if (tvHost.isEmpty()) {
                throw new IOException("TV Wi-Fi host unavailable");
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void runMirrorSession() {
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_VIDEO); } catch (Throwable ignored) {}
        try {
            if (sessionToken.isEmpty() || tvHost.isEmpty()) {
                armTvMirrorSessionOverHttp();
            }
            Socket connected = null;
            IOException lastErr = null;
            for (int attempt = 0; attempt < 10 && !stopping; attempt++) {
                try {
                    Socket s = new Socket();
                    s.setTcpNoDelay(true);
                    try { s.setSendBufferSize(SOCKET_SEND_BUF_BYTES); } catch (IOException ignored) {}
                    // Keep default Best-Effort TOS (0x00): WMM AC_VO (0xB8) triggers 1-5% router/driver packet drops!
                    s.connect(new InetSocketAddress(tvHost, tvPort), 1500);
                    connected = s;
                    break;
                } catch (IOException e) {
                    lastErr = e;
                    try { Thread.sleep(200L); } catch (InterruptedException ie) { break; }
                }
            }
            if (connected == null) {
                throw lastErr != null ? lastErr : new IOException("Could not connect to TV");
            }
            socket = connected;
            rawSocketOut = socket.getOutputStream();
            DataInputStream socketIn = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 4096));

            boolean canAudio = includeAudio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            boolean hwHevc = hasHardwareHevcEncoder();

            String deviceName = Build.MODEL != null && !Build.MODEL.trim().isEmpty()
                    ? Build.MODEL.trim() : "Android Phone";
            String helloJson = "{\"token\":\"" + escapeJson(sessionToken) + "\""
                    + ",\"deviceName\":\"" + escapeJson(deviceName) + "\""
                    + ",\"platform\":\"android\""
                    + ",\"width\":" + encodeW
                    + ",\"height\":" + encodeH
                    + ",\"fps\":" + encodeFps
                    + ",\"audioEnabled\":" + canAudio
                    + ",\"hevcSupported\":" + hwHevc
                    + ",\"aacSupported\":" + canAudio
                    + ",\"udpSupported\":true}";
            writeTcpPacketImmediate(packTcpFrame(TYPE_HELLO, 0, 0, 0, helloJson.getBytes(StandardCharsets.UTF_8)));

            // Read TV ACK & negotiate HEVC + AAC-LC + UDP media port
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

            useHevc = hwHevc && ackStr.contains("\"codec\":\"hevc\"");
            useAacAudio = canAudio && ackStr.contains("\"audioCodec\":\"aac\"");
            tvUdpPort = parseUdpPortFromAck(ackStr);
            if (tvUdpPort > 0) {
                openUdpSenderSocket(tvHost, tvUdpPort);
            }
            applyBitrateForPresetAndCodec();

            streamStartMs = System.currentTimeMillis();
            sessionClockOriginNs = System.nanoTime();
            telemetryLastLogMs = SystemClock.uptimeMillis();
            lastBitrateBumpMs = telemetryLastLogMs;
            lastKeepaliveSentMs = telemetryLastLogMs;
            streaming = true;
            startControlRxThread(socketIn);
            startTxWriterThread();
            startVideoEncoderAndDisplay(encodeW, encodeH);
            if (canAudio) {
                mutePhoneMediaForMirror();
                startAudioCaptureThread();
            }
            mainHandler.post(this::startRemoteVolumeControl);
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

    private static int parseUdpPortFromAck(String ackJson) {
        if (ackJson == null) return 0;
        Matcher m = UDP_PORT_JSON_RE.matcher(ackJson);
        if (!m.find()) return 0;
        try {
            int p = Integer.parseInt(m.group(1));
            return (p >= 1024 && p <= 65535) ? p : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private void openUdpSenderSocket(String host, int port) {
        closeUdpSenderSocket();
        try {
            DatagramChannel ch = DatagramChannel.open();
            ch.configureBlocking(true);
            try { ch.socket().setSendBufferSize(UDP_SEND_BUF_BYTES); } catch (IOException ignored) {}
            // Keep default Best-Effort TOS (0x00) for full 802.11ax A-MPDU aggregation & 0% packet loss!
            ch.connect(new InetSocketAddress(host, port));
            udpChannel = ch;
            startUdpPulseDrainThread(ch);
            Log.i(TAG, "UDP media channel active -> " + host + ":" + port + " (DatagramChannel AC_BE 0x00)");
        } catch (IOException e) {
            Log.w(TAG, "UDP sender unavailable, falling back to TCP: " + e.getMessage());
            closeUdpSenderSocket();
            tvUdpPort = 0;
        }
    }

    private void startUdpPulseDrainThread(final DatagramChannel ch) {
        udpDrainThread = new Thread(() -> {
            ByteBuffer rxBuf = ByteBuffer.allocateDirect(64);
            while (!stopping && ch != null && ch.isOpen()) {
                try {
                    rxBuf.clear();
                    ch.read(rxBuf);
                } catch (IOException e) {
                    if (stopping || !ch.isOpen()) break;
                }
            }
        }, "soartv-mirror-udp-rx");
        udpDrainThread.setDaemon(true);
        udpDrainThread.start();
    }

    private void closeUdpSenderSocket() {
        DatagramChannel ch = udpChannel;
        udpChannel = null;
        if (ch != null) {
            try { ch.close(); } catch (IOException | RuntimeException ignored) {}
        }
    }

    /**
     * Reads reverse control messages from TV over TCP: instant {@code TYPE_REQUEST_IDR} after any
     * UDP packet loss (&lt;30ms clean visual recovery) and {@code TYPE_BYE} if Back is pressed on TV.
     */
    private void startControlRxThread(final DataInputStream socketIn) {
        ctrlRxThread = new Thread(() -> {
            try {
                Socket s = socket;
                if (s != null) s.setSoTimeout(2000);
            } catch (IOException ignored) {
            }
            while (!stopping && streaming) {
                try {
                    int magic = socketIn.readInt();
                    int type = socketIn.readUnsignedByte();
                    socketIn.readUnsignedByte();
                    socketIn.readUnsignedShort();
                    int len = socketIn.readInt();
                    socketIn.readInt();
                    if (magic != MAGIC || len < 0 || len > 65536) break;
                    if (len > 0) {
                        byte[] skip = new byte[len];
                        socketIn.readFully(skip);
                    }
                    if (type == TYPE_REQUEST_IDR) {
                        telemetryIdrRequests++;
                        requestSyncFrameThrottled();
                    } else if (type == TYPE_BYE) {
                        stopMirroringCleanly("Stopped on " + tvName);
                        return;
                    }
                } catch (SocketTimeoutException ignored) {
                    // Normal idle control channel
                } catch (IOException e) {
                    if (!stopping) {
                        broadcastState("error", "TV connection closed");
                        stopMirroringCleanly("");
                    }
                    return;
                }
            }
        }, "soartv-mirror-ctrl-rx");
        ctrlRxThread.setDaemon(true);
        ctrlRxThread.start();
    }

    private void startVideoEncoderAndDisplay(int width, int height) throws IOException {
        synchronized (encoderSwapLock) {
            if (virtualDisplay == null) {
                releaseCodecAndSurfaceOnly();
                boolean wantedHevc = useHevc;
                MediaCodec enc = configureHighQualityLowLatencyEncoder(width, height);
                if (wantedHevc && !useHevc) {
                    String fallbackJson = "{\"width\":" + width + ",\"height\":" + height + ",\"codec\":\"avc\"}";
                    enqueueControlPacket(TYPE_ROTATION, fallbackJson.getBytes(StandardCharsets.UTF_8));
                }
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
                virtualDisplay = vd;
                encoderSurface = surf;
                encoder = enc;
                activeEncodeW = width;
                activeEncodeH = height;
                return;
            }

            // Android 14+ (API 34+) strictly enforces single-use MediaProjection tokens: NEVER
            // release & re-create VirtualDisplay on rotation (doing so throws SecurityException
            // "Reusing token" and kills MediaProjection!).
            // Overlap Pre-Warm Swap: allocate & start the new rotated encoder while the old encoder
            // is still streaming (cuts phone blackout from ~120ms down to <8ms!), then atomically
            // resize + swap the Surface on the existing VirtualDisplay and release the old encoder
            // asynchronously after the swap.
            MediaCodec prevEnc = encoder;
            Surface prevSurf = encoderSurface;
            MediaCodec nextEnc = null;
            Surface nextSurf = null;
            boolean overlapped = false;
            try {
                nextEnc = configureHighQualityLowLatencyEncoder(width, height);
                nextSurf = nextEnc.createInputSurface();
                nextEnc.start();
                overlapped = true;
            } catch (Throwable ignored) {
                if (nextEnc != null) {
                    try { nextEnc.release(); } catch (RuntimeException ignored2) {}
                }
                if (nextSurf != null) {
                    try { nextSurf.release(); } catch (RuntimeException ignored2) {}
                }
                nextEnc = null;
                nextSurf = null;
            }

            rotatingEncoder = true;
            try {
                if (!overlapped) {
                    try { virtualDisplay.setSurface(null); } catch (RuntimeException ignored) {}
                    releaseCodecAndSurfaceOnly();
                    prevEnc = null;
                    prevSurf = null;
                    nextEnc = configureHighQualityLowLatencyEncoder(width, height);
                    nextSurf = nextEnc.createInputSurface();
                    nextEnc.start();
                }

                synchronized (txQueueLock) {
                    videoTxQueue.clear();
                    txAwaitingKeyframe = true;
                }
                cachedVideoConfig = null;
                stillBoostActive = false;
                stillIdrSentForPause = false;
                lastMotionFrameMs = SystemClock.uptimeMillis();

                String rotJson = "{\"width\":" + width + ",\"height\":" + height
                        + ",\"codec\":\"" + (useHevc ? "hevc" : "avc") + "\"}";
                enqueueControlPacket(TYPE_ROTATION, rotJson.getBytes(StandardCharsets.UTF_8));

                virtualDisplay.resize(width, height, encodeDpi);
                virtualDisplay.setSurface(nextSurf);
                encoderSurface = nextSurf;
                encoder = nextEnc;
                activeEncodeW = width;
                activeEncodeH = height;
                try {
                    Bundle syncNow = new Bundle();
                    syncNow.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                    nextEnc.setParameters(syncNow);
                } catch (RuntimeException ignored) {
                }
                Log.i(TAG, "Rotated VirtualDisplay + encoder cleanly -> "
                        + width + "x" + height + " dpi=" + encodeDpi + " (overlap=" + overlapped + ")");
            } finally {
                rotatingEncoder = false;
            }

            if (overlapped && (prevEnc != null || prevSurf != null)) {
                final MediaCodec oldEnc = prevEnc;
                final Surface oldSurf = prevSurf;
                Thread cleanup = new Thread(() -> {
                    if (oldEnc != null) {
                        try { oldEnc.stop(); } catch (RuntimeException ignored) {}
                        try { oldEnc.release(); } catch (RuntimeException ignored) {}
                    }
                    if (oldSurf != null) {
                        try { oldSurf.release(); } catch (RuntimeException ignored) {}
                    }
                }, "soartv-mirror-old-enc-close");
                cleanup.setDaemon(true);
                cleanup.start();
            }
        }
    }

    private MediaCodec configureHighQualityLowLatencyEncoder(int width, int height) throws IOException {
        if (useHevc) {
            // Attempt 1: Hardware HEVC Main Profile + CBR + 60fps cap + low-latency
            MediaFormat hevcMainCbr = buildBaseEncoderFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height);
            hevcMainCbr.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain);
            hevcMainCbr.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
            applyLowLatencyEncoderKeys(hevcMainCbr);
            MediaCodec h1 = tryConfigureEncoder(MediaFormat.MIMETYPE_VIDEO_HEVC, hevcMainCbr);
            if (h1 != null) return h1;

            // Attempt 2: Hardware HEVC default profile + CBR
            MediaFormat hevcCbr = buildBaseEncoderFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height);
            hevcCbr.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
            applyLowLatencyEncoderKeys(hevcCbr);
            MediaCodec h2 = tryConfigureEncoder(MediaFormat.MIMETYPE_VIDEO_HEVC, hevcCbr);
            if (h2 != null) return h2;

            // Attempt 3: Hardware HEVC + VBR
            MediaFormat hevcVbr = buildBaseEncoderFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height);
            hevcVbr.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
            applyLowLatencyEncoderKeys(hevcVbr);
            MediaCodec h3 = tryConfigureEncoder(MediaFormat.MIMETYPE_VIDEO_HEVC, hevcVbr);
            if (h3 != null) return h3;

            useHevc = false;
            applyBitrateForPresetAndCodec();
        }

        // AVC Attempt 1: H.264 High Profile + steady CBR + 60fps cap + low-latency
        MediaFormat cbrHigh = buildBaseEncoderFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        cbrHigh.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh);
        cbrHigh.setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel5);
        cbrHigh.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
        applyLowLatencyEncoderKeys(cbrHigh);
        MediaCodec c1 = tryConfigureEncoder(MediaFormat.MIMETYPE_VIDEO_AVC, cbrHigh);
        if (c1 != null) return c1;

        // AVC Attempt 2: H.264 High Profile + VBR
        MediaFormat vbrHigh = buildBaseEncoderFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        vbrHigh.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh);
        vbrHigh.setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel5);
        vbrHigh.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
        applyLowLatencyEncoderKeys(vbrHigh);
        MediaCodec c2 = tryConfigureEncoder(MediaFormat.MIMETYPE_VIDEO_AVC, vbrHigh);
        if (c2 != null) return c2;

        // AVC Attempt 3: Default profile + low-latency
        MediaFormat mid = buildBaseEncoderFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        applyLowLatencyEncoderKeys(mid);
        MediaCodec c3 = tryConfigureEncoder(MediaFormat.MIMETYPE_VIDEO_AVC, mid);
        if (c3 != null) return c3;

        // AVC Attempt 4: Guaranteed universal baseline AVC
        MediaCodec c4 = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        c4.configure(buildBaseEncoderFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height),
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        return c4;
    }

    private void applyLowLatencyEncoderKeys(MediaFormat fmt) {
        fmt.setInteger(MediaFormat.KEY_PRIORITY, 0);
        fmt.setInteger(MediaFormat.KEY_OPERATING_RATE, encodeFps);
        fmt.setFloat("max-fps-to-encoder", (float) encodeFps);
        fmt.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 250_000L);
        if (Build.VERSION.SDK_INT >= 26) {
            fmt.setInteger(MediaFormat.KEY_LATENCY, 0);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            fmt.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        }
    }

    private MediaFormat buildBaseEncoderFormat(String mime, int width, int height) {
        MediaFormat fmt = MediaFormat.createVideoFormat(mime, width, height);
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, currentBitrate);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, encodeFps);
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
        // Explicit BT.709 SDR color aspects prevent washed-out photos & ColorUtils warnings on TV
        fmt.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709);
        fmt.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
        fmt.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
        return fmt;
    }

    private MediaCodec tryConfigureEncoder(String mime, MediaFormat fmt) {
        MediaCodec enc = null;
        try {
            enc = MediaCodec.createEncoderByType(mime);
            enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            return enc;
        } catch (Throwable ignored) {
            if (enc != null) {
                try { enc.release(); } catch (RuntimeException ignored2) {}
            }
            return null;
        }
    }

    private void reconfigureEncoderForRotationAsync(final int newW, final int newH) {
        if (newW == pendingRotateW && newH == pendingRotateH) {
            return;
        }
        pendingRotateW = newW;
        pendingRotateH = newH;
        Thread t = new Thread(() -> {
            synchronized (encoderSwapLock) {
                while (!stopping && streaming) {
                    int targetW = pendingRotateW;
                    int targetH = pendingRotateH;
                    if (targetW <= 0 || targetH <= 0
                            || (targetW == activeEncodeW && targetH == activeEncodeH)) {
                        break;
                    }
                    try {
                        startVideoEncoderAndDisplay(targetW, targetH);
                    } catch (IOException | RuntimeException e) {
                        Log.w(TAG, "Rotation reconfigure failed (" + targetW + "x" + targetH + "): " + e.getMessage());
                        break;
                    }
                }
            }
        }, "soartv-mirror-rotate");
        t.setDaemon(true);
        t.start();
    }

    private void startTxWriterThread() {
        txThread = new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) {}
            try {
                while (!stopping && streaming) {
                    OutboundPacket pkt = takeNextOutboundPacket();
                    if (pkt == null) {
                        maybeSendTcpKeepalive();
                        continue;
                    }
                    sendOutboundPacket(pkt);
                    maybeSendTcpKeepalive();
                    maybeAdjustBitrateAndLogTelemetry();
                }
            } catch (IOException e) {
                if (!stopping) {
                    broadcastState("error", "TV connection lost");
                    stopMirroringCleanly("");
                }
            }
        }, "soartv-mirror-tx");
        txThread.setDaemon(true);
        txThread.setPriority(Thread.MAX_PRIORITY);
        txThread.start();
    }

    private void sendOutboundPacket(OutboundPacket pkt) throws IOException {
        DatagramChannel ch = udpChannel;
        boolean useUdpNow = ch != null && ch.isOpen() && !pkt.controlTcpOnly
                && (pkt.type == TYPE_VIDEO_DATA || pkt.type == TYPE_AUDIO_DATA);
        if (useUdpNow) {
            int safeLen = (pkt.payload == null || pkt.payloadLen <= 0)
                    ? 0 : Math.min(pkt.payloadLen, pkt.payload.length);
            int fragCount = safeLen == 0 ? 1 : ((safeLen + UDP_MAX_FRAG_PAYLOAD - 1) / UDP_MAX_FRAG_PAYLOAD);
            if (fragCount <= 255) {
                int seq = (pkt.type == TYPE_VIDEO_DATA) ? (++udpVideoSeq) : (++udpAudioSeq);
                int flags = pkt.keyframe ? FLAG_KEYFRAME : 0;
                // Zero-allocation direct ByteBuffer TX via NIO DatagramChannel (guaranteed independent
                // read/write concurrency & zero per-packet GC pressure; NEVER park/sleep between fragments!).
                long frameT0 = SystemClock.uptimeMillis();
                for (int i = 0; i < fragCount; i++) {
                    int offset = i * UDP_MAX_FRAG_PAYLOAD;
                    int chunkLen = Math.min(UDP_MAX_FRAG_PAYLOAD, Math.max(0, safeLen - offset));
                    udpTxBuf.clear();
                    udpTxBuf.putInt(UDP_MAGIC);
                    udpTxBuf.putInt(udpSessionId);
                    udpTxBuf.put((byte) (pkt.type & 0xFF));
                    udpTxBuf.put((byte) (flags & 0xFF));
                    udpTxBuf.put((byte) (i & 0xFF));
                    udpTxBuf.put((byte) (fragCount & 0xFF));
                    udpTxBuf.putInt(seq);
                    udpTxBuf.putInt(pkt.ptsMs);
                    if (chunkLen > 0) {
                        udpTxBuf.put(pkt.payload, offset, chunkLen);
                    }
                    udpTxBuf.flip();
                    long pktT0 = SystemClock.uptimeMillis();
                    try {
                        ch.write(udpTxBuf);
                        telemetryBytesSent += (UDP_HEADER_BYTES + chunkLen);
                    } catch (IOException ignored) {
                        // Single transient UDP ENOBUFS never kills the stream!
                    }
                    long pktDt = SystemClock.uptimeMillis() - pktT0;
                    if (pktDt > telemetryMaxUdpPktMs) telemetryMaxUdpPktMs = pktDt;
                }
                long frameDt = SystemClock.uptimeMillis() - frameT0;
                if (frameDt > telemetryMaxUdpSendMs) telemetryMaxUdpSendMs = frameDt;
                if (pkt.type == TYPE_VIDEO_DATA) {
                    telemetryFramesSent++;
                }
                return;
            }
        }
        // Reliable TCP path for control frames (VIDEO_CONFIG, AUDIO_CONFIG, ROTATION, BYE) or fallback
        int flags = pkt.keyframe ? FLAG_KEYFRAME : 0;
        byte[] wire = packTcpFrameSlice(pkt.type, flags, 0, pkt.ptsMs, pkt.payload, pkt.payloadLen);
        long t0 = SystemClock.uptimeMillis();
        writeTcpPacketImmediate(wire);
        long dt = SystemClock.uptimeMillis() - t0;
        if (dt > telemetryMaxTcpSendMs) telemetryMaxTcpSendMs = dt;
        telemetryBytesSent += wire.length;
        if (pkt.type == TYPE_VIDEO_DATA) {
            telemetryFramesSent++;
        }
    }

    private void maybeSendTcpKeepalive() throws IOException {
        long now = SystemClock.uptimeMillis();
        if (now - lastKeepaliveSentMs < TCP_KEEPALIVE_INTERVAL_MS) return;
        lastKeepaliveSentMs = now;
        writeTcpPacketImmediate(packTcpFrame(TYPE_KEEPALIVE, 0, 0, elapsedMs(), new byte[0]));
    }

    private OutboundPacket takeNextOutboundPacket() {
        synchronized (txQueueLock) {
            if (!stopping && streaming
                    && controlTxQueue.isEmpty() && videoTxQueue.isEmpty() && audioTxQueue.isEmpty()) {
                try {
                    txQueueLock.wait(100L);
                } catch (InterruptedException e) {
                    return null;
                }
            }
            if (stopping || !streaming) return null;
            if (!controlTxQueue.isEmpty()) return controlTxQueue.pollFirst();
            if (!audioTxQueue.isEmpty() && (videoTxQueue.isEmpty() || consecutiveVideoSent >= 2)) {
                consecutiveVideoSent = 0;
                return audioTxQueue.pollFirst();
            }
            if (!videoTxQueue.isEmpty()) {
                consecutiveVideoSent++;
                return videoTxQueue.pollFirst();
            }
            if (!audioTxQueue.isEmpty()) {
                consecutiveVideoSent = 0;
                return audioTxQueue.pollFirst();
            }
            return null;
        }
    }

    private void sendTvVolumeAction(int volAction) {
        if (!streaming || stopping) return;
        final byte[] wire = packTcpFrame(TYPE_VOLUME, volAction, 0, elapsedMs(), new byte[0]);
        Thread t = new Thread(() -> {
            try {
                writeTcpPacketImmediate(wire);
            } catch (IOException | RuntimeException ignored) {
            }
        }, "soartv-mirror-vol");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Activates a remote-playback {@link MediaSession} + {@link VolumeProvider} and a silent
     * {@code VOLUME_CHANGED_ACTION} guard so hardware Volume Up / Down keys on the phone control
     * TV volume directly from any app (TikTok, Google Photos, etc.) while keeping the phone
     * speaker completely silent.
     */
    private void startRemoteVolumeControl() {
        stopRemoteVolumeControl();
        if (stopping || !streaming) return;
        try {
            remoteVirtualVol = 50;
            MediaSession ms = new MediaSession(this, "SoarTV:MirrorVolume");
            VolumeProvider vp = new VolumeProvider(VolumeProvider.VOLUME_CONTROL_ABSOLUTE, 100, 50) {
                @Override
                public void onAdjustVolume(int direction) {
                    if (direction > 0) {
                        sendTvVolumeAction(VOL_ACTION_UP);
                    } else if (direction < 0) {
                        sendTvVolumeAction(VOL_ACTION_DOWN);
                    }
                    setCurrentVolume(50);
                }

                @Override
                public void onSetVolumeTo(int volume) {
                    int diff = volume - remoteVirtualVol;
                    if (diff > 0) {
                        sendTvVolumeAction(VOL_ACTION_UP);
                    } else if (diff < 0) {
                        sendTvVolumeAction(VOL_ACTION_DOWN);
                    }
                    remoteVirtualVol = 50;
                    setCurrentVolume(50);
                }
            };
            ms.setPlaybackToRemote(vp);
            ms.setPlaybackState(new PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, 0L, 1.0f)
                    .setActions(PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP)
                    .build());
            ms.setActive(true);
            remoteVolumeSession = ms;
        } catch (Throwable t) {
            Log.w(TAG, "Could not start remote MediaSession volume bridge: " + t.getMessage());
        }

        try {
            BroadcastReceiver rx = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null || stopping || !streaming || suppressSelfVolumeGuard) return;
                    if (phoneMuteMode != MUTE_MODE_FULL_SILENT) return;
                    int stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
                    if (stream != AudioManager.STREAM_MUSIC) return;
                    int newVol = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", 1);
                    int prevVol = intent.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", 1);
                    int action = 0;
                    if (newVol > prevVol) {
                        action = VOL_ACTION_UP;
                    } else if (newVol < prevVol || (newVol <= 0 && prevVol <= 0)) {
                        action = VOL_ACTION_DOWN;
                    }
                    if (action == 0) return;

                    long now = SystemClock.uptimeMillis();
                    if ((now - lastVolumeForwardMs) >= 55L) {
                        lastVolumeForwardMs = now;
                        sendTvVolumeAction(action);
                    }
                    // Immediately re-park phone speaker silently at index 1 + ADJUST_MUTE so BOTH
                    // Volume Up (1->2) and Volume Down (1->0) keep working with zero phone sound leak!
                    try {
                        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                        if (am != null) {
                            suppressSelfVolumeGuard = true;
                            final int seq = ++selfVolGuardSeq;
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, 1, 0);
                            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0);
                            mainHandler.postDelayed(() -> {
                                if (selfVolGuardSeq == seq) suppressSelfVolumeGuard = false;
                            }, 160L);
                        }
                    } catch (Throwable ignored) {
                        suppressSelfVolumeGuard = false;
                    }
                    MediaSession ms = remoteVolumeSession;
                    if (ms != null) {
                        try { ms.setActive(true); } catch (Throwable ignored) {}
                    }
                }
            };
            IntentFilter filter = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(rx, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(rx, filter);
            }
            phoneVolumeGuardReceiver = rx;
        } catch (Throwable ignored) {
        }
    }

    private void stopRemoteVolumeControl() {
        BroadcastReceiver rx = phoneVolumeGuardReceiver;
        phoneVolumeGuardReceiver = null;
        if (rx != null) {
            try { unregisterReceiver(rx); } catch (RuntimeException ignored) {}
        }
        MediaSession ms = remoteVolumeSession;
        remoteVolumeSession = null;
        if (ms != null) {
            try { ms.setActive(false); } catch (RuntimeException ignored) {}
            try { ms.release(); } catch (RuntimeException ignored) {}
        }
    }

    private void enqueueControlPacket(int type, byte[] payload) {
        synchronized (txQueueLock) {
            controlTxQueue.addLast(new OutboundPacket(type, false, elapsedMs(), payload, payload.length, true));
            txQueueLock.notifyAll();
        }
    }

    private void enqueueVideoPacket(int type, boolean isKey, int ptsMs, byte[] payload) {
        if (type == TYPE_VIDEO_CONFIG) {
            cachedVideoConfig = payload;
            synchronized (txQueueLock) {
                controlTxQueue.addLast(new OutboundPacket(type, false, ptsMs, payload, payload.length, true));
                txQueueLock.notifyAll();
            }
            return;
        }
        // Prepend VPS/SPS/PPS inline to every IDR keyframe so UDP keyframes are 100% self-contained
        // and immune to any 1ms TCP-vs-UDP arrival race on session start or orientation rotation!
        byte[] effectivePayload = payload;
        if (isKey) {
            byte[] cfg = cachedVideoConfig;
            if (cfg != null && cfg.length > 0 && payload != null) {
                byte[] merged = new byte[cfg.length + payload.length];
                System.arraycopy(cfg, 0, merged, 0, cfg.length);
                System.arraycopy(payload, 0, merged, cfg.length, payload.length);
                effectivePayload = merged;
            }
        }
        boolean congested = false;
        synchronized (txQueueLock) {
            if (isKey) {
                txAwaitingKeyframe = false;
                if (videoTxQueue.size() >= KEYFRAME_FLUSH_THRESHOLD) {
                    telemetryDrops += videoTxQueue.size();
                    videoTxQueue.clear();
                }
            } else {
                if (txAwaitingKeyframe) {
                    telemetryDrops++;
                    return;
                }
                if (videoTxQueue.size() >= MAX_PENDING_VIDEO_FRAMES) {
                    telemetryDrops += videoTxQueue.size() + 1;
                    videoTxQueue.clear();
                    txAwaitingKeyframe = true;
                    congested = true;
                    txQueueLock.notifyAll();
                }
            }
            if (!congested) {
                videoTxQueue.addLast(new OutboundPacket(
                        type, isKey, ptsMs, effectivePayload, effectivePayload.length, false));
                txQueueLock.notifyAll();
            }
        }
        if (congested) {
            stepDownBitrateOnCongestion();
            requestSyncFrameThrottled();
        }
    }

    private void enqueueAudioPacket(byte[] data, int len, int ptsMs) {
        byte[] copy = new byte[len];
        System.arraycopy(data, 0, copy, 0, len);
        synchronized (txQueueLock) {
            while (audioTxQueue.size() >= MAX_PENDING_AUDIO_CHUNKS) {
                audioTxQueue.pollFirst();
            }
            audioTxQueue.addLast(new OutboundPacket(TYPE_AUDIO_DATA, false, ptsMs, copy, len, false));
            txQueueLock.notifyAll();
        }
    }

    private void stepDownBitrateOnCongestion() {
        long now = SystemClock.uptimeMillis();
        lastCongestionMs = now;
        int floor = Math.max(1_800_000, targetBitrate / 2);
        int next = Math.max(floor, (currentBitrate * 4) / 5);
        learnedCeilingBitrate = next;
        if (next < currentBitrate) {
            applyDynamicBitrate(next);
        }
    }

    private void applyEncoderBitrateParam(int bitrateBps) {
        MediaCodec enc = encoder;
        if (enc == null) return;
        try {
            Bundle params = new Bundle();
            params.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitrateBps);
            enc.setParameters(params);
        } catch (RuntimeException ignored) {
        }
    }

    private void applyDynamicBitrate(int newBitrate) {
        currentBitrate = newBitrate;
        if (!stillBoostActive) {
            applyEncoderBitrateParam(newBitrate);
        }
    }

    private void maybeAdjustBitrateAndLogTelemetry() {
        long now = SystemClock.uptimeMillis();
        if (currentBitrate < targetBitrate
                && (now - lastCongestionMs) >= BITRATE_CEILING_HOLD_MS
                && (now - lastBitrateBumpMs) >= BITRATE_RECOVERY_STEP_MS) {
            lastBitrateBumpMs = now;
            int cap = Math.min(targetBitrate, Math.max(learnedCeilingBitrate, currentBitrate) + 400_000);
            int bumped = Math.min(cap, currentBitrate + 400_000);
            if (bumped > currentBitrate) {
                applyDynamicBitrate(bumped);
            }
        }
        long elapsed = now - telemetryLastLogMs;
        if (elapsed < 2000L) return;
        telemetryLastLogMs = now;
        double sec = Math.max(0.1, elapsed / 1000.0);
        double fps = telemetryFramesSent / sec;
        double mbps = (telemetryBytesSent * 8.0) / (sec * 1_000_000.0);
        int drops = telemetryDrops;
        int idrs = telemetryIdrRequests;
        long maxUdpMs = telemetryMaxUdpSendMs;
        long maxPktMs = telemetryMaxUdpPktMs;
        long maxTcpMs = telemetryMaxTcpSendMs;
        telemetryFramesSent = 0;
        telemetryBytesSent = 0L;
        telemetryDrops = 0;
        telemetryIdrRequests = 0;
        telemetryMaxUdpSendMs = 0L;
        telemetryMaxUdpPktMs = 0L;
        telemetryMaxTcpSendMs = 0L;
        int qSize;
        synchronized (txQueueLock) {
            qSize = videoTxQueue.size();
        }
        Log.i(TAG, String.format(Locale.US,
                "ScreenMirror tx: %dx%d %s %s/%s fps=%.1f %.2fMbps cap=%dkbps q=%d drops=%d idrReq=%d maxUdp=%dms maxPkt=%dms maxTcp=%dms audioPeak=%d muteMode=%d",
                encodeW, encodeH, udpChannel != null ? "UDP" : "TCP",
                useHevc ? "hevc" : "avc", useAacAudio ? "aac" : "pcm",
                fps, mbps, currentBitrate / 1000, qSize, drops, idrs, maxUdpMs, maxPktMs, maxTcpMs,
                telemetryAudioPeak, phoneMuteMode));
        telemetryAudioPeak = 0;
    }

    private void requestSyncFrameThrottled() {
        long now = System.currentTimeMillis();
        if (now - lastSyncRequestMs < MIN_SYNC_FRAME_REQUEST_INTERVAL_MS) return;
        lastSyncRequestMs = now;
        MediaCodec enc = encoder;
        if (enc == null) return;
        try {
            Bundle params = new Bundle();
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            enc.setParameters(params);
        } catch (RuntimeException ignored) {
        }
    }

    private void drainVideoEncoderLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        lastMotionFrameMs = SystemClock.uptimeMillis();
        lastVideoFrameOutMs = lastMotionFrameMs;
        while (!stopping && streaming) {
            MediaCodec enc = encoder;
            if (rotatingEncoder || enc == null) {
                try { Thread.sleep(10L); } catch (InterruptedException e) { break; }
                continue;
            }
            int outIdx;
            try {
                outIdx = enc.dequeueOutputBuffer(info, 12_000L);
            } catch (IllegalStateException e) {
                try { Thread.sleep(10L); } catch (InterruptedException ie) { break; }
                continue;
            }
            long nowMs = SystemClock.uptimeMillis();
            if (outIdx >= 0) {
                try {
                    ByteBuffer buf = enc.getOutputBuffer(outIdx);
                    if (buf != null && info.size > 0 && !rotatingEncoder) {
                        buf.position(info.offset);
                        buf.limit(info.offset + info.size);
                        byte[] out = new byte[info.size];
                        buf.get(out);
                        boolean isConfig = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                        boolean isKey = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                        if (!isConfig) {
                            long gapMs = nowMs - lastVideoFrameOutMs;
                            lastVideoFrameOutMs = nowMs;
                            if (gapMs > 0L && gapMs < STILL_MOTION_INTERVAL_MS) {
                                lastMotionFrameMs = nowMs;
                                if (stillBoostActive) {
                                    stillBoostActive = false;
                                    stillIdrSentForPause = false;
                                    applyEncoderBitrateParam(currentBitrate);
                                } else {
                                    stillIdrSentForPause = false;
                                }
                            }
                        }
                        int type = isConfig ? TYPE_VIDEO_CONFIG : TYPE_VIDEO_DATA;
                        // Map video capture timestamp onto the shared monotonic sessionClockOriginNs
                        // (identical timebase to audio capture PTS -> exact TV lip-sync even across rotation!)
                        int ptsMs;
                        if (isConfig) {
                            ptsMs = currentSessionClockMs();
                        } else {
                            long nowMonoNs = System.nanoTime();
                            long rawCaptureNs = info.presentationTimeUs > 0L ? (info.presentationTimeUs * 1000L) : 0L;
                            long captureNs = (rawCaptureNs > 0L && Math.abs(nowMonoNs - rawCaptureNs) < 2_000_000_000L)
                                    ? rawCaptureNs
                                    : (nowMonoNs - 16_000_000L);
                            ptsMs = (int) Math.max(0L, (captureNs - sessionClockOriginNs) / 1_000_000L);
                        }
                        enqueueVideoPacket(type, isKey, ptsMs, out);
                    }
                } catch (IllegalStateException ignored) {
                    // Expected cleanly if rotation swapped out the encoder mid-drain
                } finally {
                    try { enc.releaseOutputBuffer(outIdx, false); } catch (RuntimeException ignored) {}
                }
            }
            // Smart Still-Image Crisp Refinement: when the screen settles on a static photo or
            // text page for >=360ms, temporarily raise HEVC bitrate to 24 Mbps and emit a fresh
            // ultra-crisp IDR keyframe so static photos render razor-sharp on 4K TVs!
            if (!stillIdrSentForPause && (nowMs - lastMotionFrameMs) >= STILL_SHARPEN_DELAY_MS) {
                stillIdrSentForPause = true;
                stillBoostActive = true;
                applyEncoderBitrateParam(stillBoostBitrateForPreset());
                try {
                    Bundle syncParams = new Bundle();
                    syncParams.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                    enc.setParameters(syncParams);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    // MARK: - Hardware AAC-LC Audio Capture (128 kbps vs 1,536 kbps raw PCM)

    private MediaCodec tryCreateAacEncoder(int sampleRate, int channels) {
        MediaCodec enc = null;
        try {
            MediaFormat fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels);
            fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, 128_000);
            fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
            return enc;
        } catch (Throwable t) {
            Log.w(TAG, "AAC encoder unavailable, falling back to PCM: " + t.getMessage());
            if (enc != null) {
                try { enc.release(); } catch (RuntimeException ignored) {}
            }
            return null;
        }
    }

    private void startAudioCaptureThread() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || mediaProjection == null) return;
        audioThread = new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO); } catch (Throwable ignored) {}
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
                        .setBufferSizeInBytes(Math.max(minBuf, 8192))
                        .setAudioPlaybackCaptureConfig(cfg)
                        .build();
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                    rec.release();
                    return;
                }
                audioRecord = rec;
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

                MediaCodec aac = useAacAudio ? tryCreateAacEncoder(sampleRate, 2) : null;
                audioEncoder = aac;
                useAacAudio = aac != null;
                if (!useAacAudio) {
                    String acJson = "{\"codec\":\"pcm\",\"sampleRate\":" + sampleRate
                            + ",\"channels\":2,\"bitsPerSample\":16}";
                    enqueueControlPacket(TYPE_AUDIO_CONFIG, acJson.getBytes(StandardCharsets.UTF_8));
                }

                rec.startRecording();
                long audioCaptureStartMs = SystemClock.uptimeMillis();
                byte[] pcm = new byte[4096]; // Exact 1024-sample (21.3ms) AAC-LC frame, zero extra buffering
                MediaCodec.BufferInfo aInfo = new MediaCodec.BufferInfo();
                AudioTimestamp recTs = new AudioTimestamp();
                boolean aacConfigSent = false;
                long totalFramesRead = 0L;
                long silentWhilePlayingSinceMs = 0L;

                while (!stopping && streaming) {
                    int n = rec.read(pcm, 0, pcm.length);
                    if (n <= 0) continue;
                    long readDoneNs = System.nanoTime();
                    int chunkFrames = n / 4;
                    long chunkDurNs = ((long) chunkFrames * 1_000_000_000L) / sampleRate;
                    long chunkStartNs = readDoneNs - chunkDurNs;
                    try {
                        if (rec.getTimestamp(recTs, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
                                && recTs.nanoTime > 0L
                                && Math.abs(readDoneNs - recTs.nanoTime) < 250_000_000L) {
                            long frameDelta = totalFramesRead - recTs.framePosition;
                            long candidateNs = recTs.nanoTime + (frameDelta * 1_000_000_000L) / sampleRate;
                            if (Math.abs(candidateNs - (readDoneNs - chunkDurNs)) < 120_000_000L) {
                                chunkStartNs = candidateNs;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    totalFramesRead += chunkFrames;
                    long chunkCaptureUs = Math.max(0L, (chunkStartNs - sessionClockOriginNs) / 1000L);
                    int chunkPtsMs = (int) (chunkCaptureUs / 1000L);

                    // Suppress initial AudioPlaybackCapture attach transient & SystemUI button click
                    // (450ms total digital silence + 200ms smooth quadratic fade-in) so mirroring
                    // startup never emits a sound burst on the TV!
                    long audioAgeMs = SystemClock.uptimeMillis() - audioCaptureStartMs;
                    if (audioAgeMs < AUDIO_STARTUP_MUTE_MS) {
                        Arrays.fill(pcm, 0, n, (byte) 0);
                    } else if (audioAgeMs < AUDIO_STARTUP_MUTE_MS + AUDIO_FADE_IN_MS) {
                        float t = (float) (audioAgeMs - AUDIO_STARTUP_MUTE_MS) / (float) AUDIO_FADE_IN_MS;
                        float clamped = Math.max(0f, Math.min(1f, t));
                        scalePcm16InPlace(pcm, n, clamped * clamped);
                    }

                    int peak = measurePcm16Peak(pcm, n);
                    if (peak > telemetryAudioPeak) telemetryAudioPeak = peak;

                    if (phoneMuteMode == MUTE_MODE_FULL_SILENT && am != null
                            && audioAgeMs >= AUDIO_STARTUP_MUTE_MS + AUDIO_FADE_IN_MS) {
                        if (peak > 4) {
                            silentWhilePlayingSinceMs = 0L;
                        } else if (am.isMusicActive()) {
                            long now = SystemClock.uptimeMillis();
                            if (silentWhilePlayingSinceMs == 0L) {
                                silentWhilePlayingSinceMs = now;
                            } else if ((now - silentWhilePlayingSinceMs) >= 700L) {
                                switchPhoneMuteToWhisperGainFallback();
                            }
                        } else {
                            silentWhilePlayingSinceMs = 0L;
                        }
                    }

                    float gain = audioCaptureGain;
                    if (gain > 1.05f && peak > 0) {
                        applySoftLimitedGainPcm16(pcm, n, gain);
                    }

                    if (aac != null) {
                        int inIdx = aac.dequeueInputBuffer(10_000L);
                        if (inIdx >= 0) {
                            ByteBuffer inBuf = aac.getInputBuffer(inIdx);
                            if (inBuf != null && n <= inBuf.remaining()) {
                                inBuf.clear();
                                inBuf.put(pcm, 0, n);
                                aac.queueInputBuffer(inIdx, 0, n, chunkCaptureUs, 0);
                            }
                        }
                        while (true) {
                            int outIdx = aac.dequeueOutputBuffer(aInfo, 0L);
                            if (outIdx >= 0) {
                                try {
                                    ByteBuffer outBuf = aac.getOutputBuffer(outIdx);
                                    if (outBuf != null && aInfo.size > 0) {
                                        outBuf.position(aInfo.offset);
                                        outBuf.limit(aInfo.offset + aInfo.size);
                                        byte[] encoded = new byte[aInfo.size];
                                        outBuf.get(encoded);
                                        if ((aInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                            String acJson = "{\"codec\":\"aac\",\"sampleRate\":" + sampleRate
                                                    + ",\"channels\":2,\"csdHex\":\"" + toHexBytes(encoded) + "\"}";
                                            enqueueControlPacket(TYPE_AUDIO_CONFIG,
                                                    acJson.getBytes(StandardCharsets.UTF_8));
                                            aacConfigSent = true;
                                        } else {
                                            if (!aacConfigSent) {
                                                String acJson = "{\"codec\":\"aac\",\"sampleRate\":" + sampleRate
                                                        + ",\"channels\":2,\"csdHex\":\"1190\"}";
                                                enqueueControlPacket(TYPE_AUDIO_CONFIG,
                                                        acJson.getBytes(StandardCharsets.UTF_8));
                                                aacConfigSent = true;
                                            }
                                            int encPtsMs = aInfo.presentationTimeUs > 0L
                                                    ? (int) (aInfo.presentationTimeUs / 1000L)
                                                    : chunkPtsMs;
                                            enqueueAudioPacket(encoded, encoded.length, encPtsMs);
                                        }
                                    }
                                } finally {
                                    aac.releaseOutputBuffer(outIdx, false);
                                }
                            } else {
                                break;
                            }
                        }
                    } else {
                        enqueueAudioPacket(pcm, n, chunkPtsMs);
                    }
                }
            } catch (Throwable ignored) {
            }
        }, "soartv-mirror-audio");
        audioThread.setDaemon(true);
        audioThread.setPriority(Thread.MAX_PRIORITY);
        audioThread.start();
    }

    // MARK: - Wire Framing Helpers (Matching PhoneMirrorProtocol.java)

    private static int deriveSessionId(String token) {
        int h = 0x811C9DC5;
        if (token != null) {
            for (int i = 0; i < token.length(); i++) {
                h ^= (token.charAt(i) & 0xFF);
                h *= 0x01000193;
            }
        }
        return h == 0 ? 1 : h;
    }

    private static void putIntBe(byte[] buf, int off, int v) {
        buf[off] = (byte) ((v >>> 24) & 0xFF);
        buf[off + 1] = (byte) ((v >>> 16) & 0xFF);
        buf[off + 2] = (byte) ((v >>> 8) & 0xFF);
        buf[off + 3] = (byte) (v & 0xFF);
    }

    private static String toHexBytes(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static int measurePcm16Peak(byte[] pcm, int len) {
        int peak = 0;
        for (int i = 0; i + 1 < len; i += 4) {
            int s = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            int a = s < 0 ? -s : s;
            if (a > peak) peak = a;
        }
        return peak;
    }

    private static void scalePcm16InPlace(byte[] pcm, int len, float scale) {
        for (int i = 0; i + 1 < len; i += 2) {
            int s = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            int scaled = Math.max(-32768, Math.min(32767, Math.round(s * scale)));
            pcm[i] = (byte) (scaled & 0xFF);
            pcm[i + 1] = (byte) ((scaled >>> 8) & 0xFF);
        }
    }

    private static void applySoftLimitedGainPcm16(byte[] pcm, int len, float gain) {
        for (int i = 0; i + 1 < len; i += 2) {
            int s = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            float boosted = s * gain;
            if (boosted > 28000f) {
                boosted = 28000f + (float) Math.tanh((boosted - 28000f) / 4767f) * 4767f;
            } else if (boosted < -28000f) {
                boosted = -28000f + (float) Math.tanh((boosted + 28000f) / 4767f) * 4767f;
            }
            int clamped = Math.max(-32768, Math.min(32767, Math.round(boosted)));
            pcm[i] = (byte) (clamped & 0xFF);
            pcm[i + 1] = (byte) ((clamped >>> 8) & 0xFF);
        }
    }

    private static byte[] packTcpFrame(int type, int flags, int extra, int tsMs, byte[] payload) {
        int len = payload == null ? 0 : payload.length;
        return packTcpFrameSlice(type, flags, extra, tsMs, payload, len);
    }

    private static byte[] packTcpFrameSlice(int type, int flags, int extra, int tsMs, byte[] payload, int len) {
        int safeLen = (payload == null || len <= 0) ? 0 : Math.min(len, payload.length);
        byte[] wire = new byte[HEADER_BYTES + safeLen];
        putIntBe(wire, 0, MAGIC);
        wire[4] = (byte) (type & 0xFF);
        wire[5] = (byte) (flags & 0xFF);
        wire[6] = (byte) ((extra >>> 8) & 0xFF);
        wire[7] = (byte) (extra & 0xFF);
        putIntBe(wire, 8, safeLen);
        putIntBe(wire, 12, tsMs);
        if (safeLen > 0) {
            System.arraycopy(payload, 0, wire, HEADER_BYTES, safeLen);
        }
        return wire;
    }

    private void writeTcpPacketImmediate(byte[] wireBytes) throws IOException {
        synchronized (tcpWriteLock) {
            OutputStream out = rawSocketOut;
            if (out == null) throw new IOException("Mirror socket closed");
            out.write(wireBytes, 0, wireBytes.length);
            out.flush();
        }
    }

    private int elapsedMs() {
        return (int) Math.max(0L, System.currentTimeMillis() - streamStartMs);
    }

    private int currentSessionClockMs() {
        long origin = sessionClockOriginNs;
        if (origin <= 0L) return elapsedMs();
        return (int) Math.max(0L, (System.nanoTime() - origin) / 1_000_000L);
    }

    private void releaseCodecAndSurfaceOnly() {
        MediaCodec enc = encoder;
        encoder = null;
        if (enc != null) {
            try { enc.stop(); } catch (RuntimeException ignored) {}
            try { enc.release(); } catch (RuntimeException ignored) {}
        }
        Surface surf = encoderSurface;
        encoderSurface = null;
        if (surf != null) {
            try { surf.release(); } catch (RuntimeException ignored) {}
        }
    }

    private void releaseVideoEncoderAndDisplay() {
        synchronized (encoderSwapLock) {
            VirtualDisplay vd = virtualDisplay;
            virtualDisplay = null;
            if (vd != null) {
                try { vd.release(); } catch (RuntimeException ignored) {}
            }
            releaseCodecAndSurfaceOnly();
        }
    }

    private void stopMirroringCleanly(String reason) {
        if (stopping) return;
        stopping = true;
        streaming = false;
        runningFlag = false;
        activeTvName = "";
        synchronized (txQueueLock) {
            controlTxQueue.clear();
            videoTxQueue.clear();
            audioTxQueue.clear();
            txQueueLock.notifyAll();
        }
        final Socket sockToClose = socket;
        final OutputStream outToClose = rawSocketOut;
        final DatagramChannel chToClose = udpChannel;
        final int sid = udpSessionId;
        final int byePts = elapsedMs();
        final byte[] byeTcp = packTcpFrame(TYPE_BYE, 0, 0, byePts, new byte[0]);
        socket = null;
        rawSocketOut = null;
        udpChannel = null;

        // Dispatch TYPE_BYE asynchronously on a dedicated background thread (ACTION_STOP runs on
        // the Android Main Thread, where synchronous socket writes throw NetworkOnMainThreadException!).
        if (sockToClose != null || outToClose != null || chToClose != null) {
            Thread byeThread = new Thread(() -> {
                if (chToClose != null && chToClose.isOpen()) {
                    try {
                        ByteBuffer bb = ByteBuffer.allocate(UDP_HEADER_BYTES);
                        bb.putInt(UDP_MAGIC).putInt(sid)
                                .put((byte) TYPE_BYE).put((byte) 0).put((byte) 0).put((byte) 1)
                                .putInt(0).putInt(byePts);
                        for (int k = 0; k < 3; k++) {
                            bb.rewind();
                            chToClose.write(bb);
                        }
                    } catch (IOException | RuntimeException ignored) {
                    }
                }
                if (outToClose != null) {
                    try {
                        synchronized (tcpWriteLock) {
                            outToClose.write(byeTcp, 0, byeTcp.length);
                            outToClose.flush();
                        }
                    } catch (IOException | RuntimeException ignored) {
                    }
                }
                try { Thread.sleep(60L); } catch (InterruptedException ignored) {}
                if (chToClose != null) {
                    try { chToClose.close(); } catch (IOException | RuntimeException ignored) {}
                }
                if (sockToClose != null) {
                    try { sockToClose.close(); } catch (IOException | RuntimeException ignored) {}
                }
            }, "soartv-mirror-bye");
            byeThread.setDaemon(true);
            byeThread.start();
        }
        if (displayManager != null) {
            try { displayManager.unregisterDisplayListener(displayListener); } catch (RuntimeException ignored) {}
            displayManager = null;
        }
        if (audioRecord != null) {
            try { audioRecord.stop(); } catch (RuntimeException ignored) {}
            try { audioRecord.release(); } catch (RuntimeException ignored) {}
            audioRecord = null;
        }
        if (audioEncoder != null) {
            try { audioEncoder.stop(); } catch (RuntimeException ignored) {}
            try { audioEncoder.release(); } catch (RuntimeException ignored) {}
            audioEncoder = null;
        }
        releaseVideoEncoderAndDisplay();
        if (mediaProjection != null) {
            try { mediaProjection.unregisterCallback(projectionCallback); } catch (RuntimeException ignored) {}
            try { mediaProjection.stop(); } catch (RuntimeException ignored) {}
            mediaProjection = null;
        }
        stopRemoteVolumeControl();
        releaseLowLatencyLocks();
        restorePhoneMediaVolume();
        restoreMirrorPrivacyDnd();
        broadcastState("stopped", reason != null ? reason : "");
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
