package io.soartv.remote;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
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
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Surface;
import android.view.WindowManager;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Locale;

/**
 * High-sharpness, ultra-low-latency native Android Screen &amp; Internal Audio Mirroring foreground
 * service for SoarTV.
 *
 * <p><b>Why:</b> Lets Android phones (including Samsung Galaxy devices where system Google Cast
 * mirroring is restricted) mirror their full screen and internal app audio to any 4K SoarTV display
 * over local Wi-Fi at crisp 60fps resolution with zero Wi-Fi saturation lag, automatic Calls-Only
 * notification censoring/muting, phone speaker muting while mirroring audio, and a 1-tap
 * Stop Mirroring notification.
 *
 * <p><b>What:</b> Negotiates hardware HEVC (H.265) video (with automatic H.264 fallback) capped to
 * 60fps on 120Hz displays ({@code max-fps-to-encoder}) and 128 kbps hardware AAC-LC audio (12x less
 * bandwidth than raw PCM, with PCM fallback), paired with an anti-sawtooth learned bitrate ceiling
 * and GOP-safe bounded TX queue over LAN TCP port {@code 8486}.
 */
public final class ScreenMirrorService extends Service {
    private static final String TAG = "SoarTvMirror";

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

    // Shared STVM binary wire protocol constants (matching PhoneMirrorProtocol.java on TV)
    private static final int MAGIC = 0x5354564D;
    private static final int HEADER_BYTES = 16;
    private static final int TYPE_HELLO = 0x01;
    private static final int TYPE_VIDEO_CONFIG = 0x02;
    private static final int TYPE_VIDEO_DATA = 0x03;
    private static final int TYPE_AUDIO_CONFIG = 0x04;
    private static final int TYPE_AUDIO_DATA = 0x05;
    private static final int TYPE_ROTATION = 0x06;
    private static final int TYPE_BYE = 0x08;
    private static final int TYPE_ACK = 0x09;
    private static final int FLAG_KEYFRAME = 0x01;

    // Tight 128 KB TCP send buffer prevents kernel bufferbloat; 45-frame TX queue absorbs brief
    // Wi-Fi hiccups cleanly without breaking the GOP; learned ceiling eliminates 10s sawtooth stalls!
    private static final int SOCKET_SEND_BUF_BYTES = 128 * 1024;
    private static final int MAX_PENDING_VIDEO_FRAMES = 45;
    private static final int KEYFRAME_FLUSH_THRESHOLD = 14;
    private static final int MAX_PENDING_AUDIO_CHUNKS = 24;
    private static final long MIN_SYNC_FRAME_REQUEST_INTERVAL_MS = 400L;
    private static final long BITRATE_CEILING_HOLD_MS = 30_000L;
    private static final long BITRATE_RECOVERY_STEP_MS = 10_000L;

    // Audio speaker mute modes
    private static final int MUTE_MODE_OFF = 0;
    private static final int MUTE_MODE_FULL_SILENT = 1;
    private static final int MUTE_MODE_WHISPER_GAIN = 2;

    private static volatile boolean runningFlag = false;
    private static volatile String activeTvName = "";
    private static volatile String activeQuality = "1080p";
    private static volatile boolean activeAudio = true;

    private static final class OutboundPacket {
        final int type;
        final boolean keyframe;
        final byte[] wireBytes;

        OutboundPacket(int type, boolean keyframe, byte[] wireBytes) {
            this.type = type;
            this.keyframe = keyframe;
            this.wireBytes = wireBytes;
        }
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object txQueueLock = new Object();
    private final ArrayDeque<OutboundPacket> controlTxQueue = new ArrayDeque<>();
    private final ArrayDeque<OutboundPacket> videoTxQueue = new ArrayDeque<>();
    private final ArrayDeque<OutboundPacket> audioTxQueue = new ArrayDeque<>();

    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private MediaCodec encoder;
    private Surface encoderSurface;
    private AudioRecord audioRecord;
    private MediaCodec audioEncoder;
    private WifiManager.WifiLock wifiLock;
    private DisplayManager displayManager;
    private Socket socket;
    private OutputStream rawSocketOut;
    private Thread videoThread;
    private Thread txThread;
    private Thread audioThread;

    private volatile boolean stopping = false;
    private volatile boolean streaming = false;
    private String tvHost = "";
    private int tvPort = 8486;
    private String sessionToken = "";
    private String tvName = "SoarTV";
    private String quality = "1080p";
    private boolean includeAudio = true;
    private boolean useHevc = false;
    private boolean useAacAudio = false;
    private int encodeW = 992;
    private int encodeH = 2160;
    private int encodeDpi = 320;
    private int encodeFps = 60;
    private int targetBitrate = 4_800_000;
    private int learnedCeilingBitrate = 4_800_000;
    private volatile int currentBitrate = 4_800_000;
    private long streamStartMs = 0L;
    private long lastSyncRequestMs = 0L;
    private long lastCongestionMs = 0L;
    private long lastBitrateBumpMs = 0L;
    private boolean txAwaitingKeyframe = false;
    private int consecutiveVideoSent = 0;

    // Privacy DND & Phone Speaker Mute state
    private boolean privacyDndApplied = false;
    private boolean phoneVolumeModified = false;
    private volatile int phoneMuteMode = MUTE_MODE_OFF;
    private volatile float audioCaptureGain = 1.0f;

    // Live TX telemetry counters (logged every 2s)
    private long telemetryLastLogMs = 0L;
    private int telemetryFramesSent = 0;
    private int telemetryDrops = 0;
    private long telemetryBytesSent = 0L;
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
        applyMirrorPrivacyDnd();
        startForegroundNotification();
        acquireLowLatencyWifiLock();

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
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
            phoneVolumeModified = true;
            phoneMuteMode = MUTE_MODE_FULL_SILENT;
            audioCaptureGain = 1.0f;
            Log.i(TAG, "Muted phone media speaker for TV-only audio mirroring");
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

    // MARK: - Wi-Fi Lock & 1-Tap "Stop Mirroring" Foreground Notification

    private void acquireLowLatencyWifiLock() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return;
            int mode = Build.VERSION.SDK_INT >= 29
                    ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifiLock = wm.createWifiLock(mode, "SoarTV:MirrorTxLowLatency");
            wifiLock.setReferenceCounted(false);
            wifiLock.acquire();
        } catch (Throwable ignored) {
        }
    }

    private void releaseLowLatencyWifiLock() {
        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (Throwable ignored) {
        }
        wifiLock = null;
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
        int piFlags = Build.VERSION.SDK_INT >= 23
                ? (PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags);

        String subtitle = privacyDndApplied
                ? "Notifications muted · Tap to stop mirroring"
                : "Tap to stop mirroring";

        // Tapping anywhere on the notification OR the Stop Mirroring button stops mirroring immediately!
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
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (wm != null && wm.getDefaultDisplay() != null) {
            wm.getDefaultDisplay().getRealMetrics(dm);
        } else {
            dm = getResources().getDisplayMetrics();
        }
        int rawW = Math.max(360, dm.widthPixels);
        int rawH = Math.max(360, dm.heightPixels);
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
        // HEVC delivers ~2x sharper quality per bit than H.264, keeping total Wi-Fi throughput
        // comfortably below the ~7 Mbps double-hop LAN ceiling (zero saturation, zero freezes!).
        if ("720p".equalsIgnoreCase(quality)) {
            targetBitrate = useHevc ? 3_200_000 : 3_800_000;
        } else if ("smooth".equalsIgnoreCase(quality)) {
            targetBitrate = useHevc ? 2_000_000 : 2_400_000;
        } else {
            targetBitrate = useHevc ? 4_800_000 : 5_500_000;
        }
        learnedCeilingBitrate = targetBitrate;
        currentBitrate = targetBitrate;
    }

    private static int alignDown(int v, int align) {
        return Math.max(320, (v / align) * align);
    }

    // MARK: - Streaming Session, HEVC/AVC Encoder & GOP-Safe Anti-Sawtooth TX

    private void runMirrorSession() {
        try {
            Socket connected = null;
            IOException lastErr = null;
            for (int attempt = 0; attempt < 10 && !stopping; attempt++) {
                try {
                    Socket s = new Socket();
                    s.setTcpNoDelay(true);
                    try { s.setSendBufferSize(SOCKET_SEND_BUF_BYTES); } catch (IOException ignored) {}
                    try { s.setTrafficClass(0xB8); } catch (IOException ignored) {}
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
                    + ",\"aacSupported\":" + canAudio + "}";
            writePacketImmediate(packFrame(TYPE_HELLO, 0, 0, 0, helloJson.getBytes(StandardCharsets.UTF_8)));

            // Read TV ACK & negotiate HEVC + AAC-LC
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
            applyBitrateForPresetAndCodec();

            streamStartMs = System.currentTimeMillis();
            telemetryLastLogMs = SystemClock.uptimeMillis();
            lastBitrateBumpMs = telemetryLastLogMs;
            streaming = true;
            startTxWriterThread();
            startVideoEncoderAndDisplay(encodeW, encodeH);
            if (canAudio) {
                mutePhoneMediaForMirror();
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
        boolean wantedHevc = useHevc;
        MediaCodec enc = configureHighQualityLowLatencyEncoder(width, height);
        // If HEVC failed to configure on this device and fell back to AVC, notify TV before streaming frames!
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
        encoder = enc;
        encoderSurface = surf;
        virtualDisplay = vd;
    }

    private MediaCodec configureHighQualityLowLatencyEncoder(int width, int height) throws IOException {
        if (useHevc) {
            // Attempt 1: Hardware HEVC (H.265) + CBR + 60fps cap + low-latency
            MediaFormat hevcCbr = buildBaseEncoderFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height);
            hevcCbr.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
            applyLowLatencyEncoderKeys(hevcCbr);
            MediaCodec h1 = tryConfigureEncoder(MediaFormat.MIMETYPE_VIDEO_HEVC, hevcCbr);
            if (h1 != null) return h1;

            // Attempt 2: Hardware HEVC + VBR + 60fps cap
            MediaFormat hevcVbr = buildBaseEncoderFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height);
            hevcVbr.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
            applyLowLatencyEncoderKeys(hevcVbr);
            MediaCodec h2 = tryConfigureEncoder(MediaFormat.MIMETYPE_VIDEO_HEVC, hevcVbr);
            if (h2 != null) return h2;

            // Fallback to AVC cleanly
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

        // AVC Attempt 2: H.264 High Profile + VBR + low-latency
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
        // Critical for 120Hz phones (Galaxy S23): caps SurfaceFlinger input cleanly at 60fps
        // instead of pumping 80-120fps bursts into a 60Hz TV and saturating Wi-Fi!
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
        Thread t = new Thread(() -> {
            try {
                synchronized (txQueueLock) {
                    videoTxQueue.clear();
                    txAwaitingKeyframe = true;
                }
                String rotJson = "{\"width\":" + newW + ",\"height\":" + newH
                        + ",\"codec\":\"" + (useHevc ? "hevc" : "avc") + "\"}";
                enqueueControlPacket(TYPE_ROTATION, rotJson.getBytes(StandardCharsets.UTF_8));
                startVideoEncoderAndDisplay(newW, newH);
            } catch (IOException | RuntimeException ignored) {
            }
        }, "soartv-mirror-rotate");
        t.setDaemon(true);
        t.start();
    }

    private void startTxWriterThread() {
        txThread = new Thread(() -> {
            try {
                while (!stopping && streaming) {
                    OutboundPacket pkt = takeNextOutboundPacket();
                    if (pkt == null) break;
                    writePacketImmediate(pkt.wireBytes);
                    telemetryBytesSent += pkt.wireBytes.length;
                    if (pkt.type == TYPE_VIDEO_DATA) {
                        telemetryFramesSent++;
                    }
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
        txThread.setPriority(Thread.MAX_PRIORITY - 1);
        txThread.start();
    }

    private OutboundPacket takeNextOutboundPacket() {
        synchronized (txQueueLock) {
            while (!stopping && streaming
                    && controlTxQueue.isEmpty() && videoTxQueue.isEmpty() && audioTxQueue.isEmpty()) {
                try {
                    txQueueLock.wait(200L);
                } catch (InterruptedException e) {
                    return null;
                }
            }
            if (stopping || !streaming) return null;
            if (!controlTxQueue.isEmpty()) return controlTxQueue.pollFirst();
            // Fair interleaving: tiny AAC audio frames (~340 bytes) never starve behind video.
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

    private void enqueueControlPacket(int type, byte[] payload) {
        byte[] wire = packFrame(type, 0, 0, elapsedMs(), payload);
        synchronized (txQueueLock) {
            controlTxQueue.addLast(new OutboundPacket(type, false, wire));
            txQueueLock.notifyAll();
        }
    }

    private void enqueueVideoPacket(int type, boolean isKey, byte[] payload) {
        int flags = isKey ? FLAG_KEYFRAME : 0;
        byte[] wire = packFrame(type, flags, 0, elapsedMs(), payload);
        if (type == TYPE_VIDEO_CONFIG) {
            synchronized (txQueueLock) {
                controlTxQueue.addLast(new OutboundPacket(type, false, wire));
                txQueueLock.notifyAll();
            }
            return;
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
                    // Genuine Wi-Fi stall (>750ms): drop stale GOP tail & request fast IDR recovery.
                    telemetryDrops += videoTxQueue.size() + 1;
                    videoTxQueue.clear();
                    txAwaitingKeyframe = true;
                    congested = true;
                    txQueueLock.notifyAll();
                }
            }
            if (!congested) {
                videoTxQueue.addLast(new OutboundPacket(type, isKey, wire));
                txQueueLock.notifyAll();
            }
        }
        if (congested) {
            stepDownBitrateOnCongestion();
            requestSyncFrameThrottled();
        }
    }

    private void enqueueAudioPacket(byte[] data, int len) {
        byte[] wire = packFrameSlice(TYPE_AUDIO_DATA, 0, 0, elapsedMs(), data, len);
        synchronized (txQueueLock) {
            while (audioTxQueue.size() >= MAX_PENDING_AUDIO_CHUNKS) {
                audioTxQueue.pollFirst();
            }
            audioTxQueue.addLast(new OutboundPacket(TYPE_AUDIO_DATA, false, wire));
            txQueueLock.notifyAll();
        }
    }

    private void stepDownBitrateOnCongestion() {
        long now = SystemClock.uptimeMillis();
        lastCongestionMs = now;
        int floor = Math.max(1_800_000, targetBitrate / 2);
        int next = Math.max(floor, (currentBitrate * 4) / 5);
        // Lock learned ceiling at the stepped-down rate so we NEVER sawtooth back into the wall!
        learnedCeilingBitrate = next;
        if (next < currentBitrate) {
            applyDynamicBitrate(next);
        }
    }

    private void applyDynamicBitrate(int newBitrate) {
        currentBitrate = newBitrate;
        MediaCodec enc = encoder;
        if (enc == null) return;
        try {
            Bundle params = new Bundle();
            params.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, newBitrate);
            enc.setParameters(params);
        } catch (RuntimeException ignored) {
        }
    }

    private void maybeAdjustBitrateAndLogTelemetry() {
        long now = SystemClock.uptimeMillis();
        // Anti-sawtooth: only probe upward gently after 30s of zero congestion, max +10% every 10s.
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
        telemetryFramesSent = 0;
        telemetryBytesSent = 0L;
        telemetryDrops = 0;
        int qSize;
        synchronized (txQueueLock) {
            qSize = videoTxQueue.size();
        }
        Log.i(TAG, String.format(Locale.US,
                "ScreenMirror tx: %dx%d %s/%s fps=%.1f %.2fMbps cap=%dkbps q=%d drops=%d audioPeak=%d muteMode=%d",
                encodeW, encodeH, useHevc ? "hevc" : "avc", useAacAudio ? "aac" : "pcm",
                fps, mbps, currentBitrate / 1000, qSize, drops,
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
        while (!stopping && streaming) {
            MediaCodec enc = encoder;
            if (enc == null) {
                try { Thread.sleep(15L); } catch (InterruptedException e) { break; }
                continue;
            }
            int outIdx;
            try {
                outIdx = enc.dequeueOutputBuffer(info, 12_000L);
            } catch (IllegalStateException e) {
                try { Thread.sleep(15L); } catch (InterruptedException ie) { break; }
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
                        enqueueVideoPacket(type, isKey, out);
                    }
                } finally {
                    try { enc.releaseOutputBuffer(outIdx, false); } catch (RuntimeException ignored) {}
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
                        .setBufferSizeInBytes(Math.max(minBuf * 2, 16384))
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
                // 4096 bytes = 1024 stereo 16-bit samples = exact 1 AAC-LC frame (21.33ms)
                byte[] pcm = new byte[useAacAudio ? 4096 : 7680];
                MediaCodec.BufferInfo aInfo = new MediaCodec.BufferInfo();
                boolean aacConfigSent = false;
                long audioPtsUs = 0L;
                long silentWhilePlayingSinceMs = 0L;

                while (!stopping && streaming) {
                    int n = rec.read(pcm, 0, pcm.length);
                    if (n <= 0) continue;

                    int peak = measurePcm16Peak(pcm, n);
                    if (peak > telemetryAudioPeak) telemetryAudioPeak = peak;

                    if (phoneMuteMode == MUTE_MODE_FULL_SILENT && am != null) {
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
                                aac.queueInputBuffer(inIdx, 0, n, audioPtsUs, 0);
                                audioPtsUs += (n / 4L) * 1_000_000L / sampleRate;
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
                                            enqueueAudioPacket(encoded, encoded.length);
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
                        enqueueAudioPacket(pcm, n);
                    }
                }
            } catch (Throwable ignored) {
            }
        }, "soartv-mirror-audio");
        audioThread.setDaemon(true);
        audioThread.start();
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

    private static byte[] packFrame(int type, int flags, int extra, int tsMs, byte[] payload) {
        int len = payload == null ? 0 : payload.length;
        return packFrameSlice(type, flags, extra, tsMs, payload, len);
    }

    private static byte[] packFrameSlice(int type, int flags, int extra, int tsMs, byte[] payload, int len) {
        int safeLen = (payload == null || len <= 0) ? 0 : Math.min(len, payload.length);
        byte[] wire = new byte[HEADER_BYTES + safeLen];
        wire[0] = (byte) ((MAGIC >>> 24) & 0xFF);
        wire[1] = (byte) ((MAGIC >>> 16) & 0xFF);
        wire[2] = (byte) ((MAGIC >>> 8) & 0xFF);
        wire[3] = (byte) (MAGIC & 0xFF);
        wire[4] = (byte) (type & 0xFF);
        wire[5] = (byte) (flags & 0xFF);
        wire[6] = (byte) ((extra >>> 8) & 0xFF);
        wire[7] = (byte) (extra & 0xFF);
        wire[8] = (byte) ((safeLen >>> 24) & 0xFF);
        wire[9] = (byte) ((safeLen >>> 16) & 0xFF);
        wire[10] = (byte) ((safeLen >>> 8) & 0xFF);
        wire[11] = (byte) (safeLen & 0xFF);
        wire[12] = (byte) ((tsMs >>> 24) & 0xFF);
        wire[13] = (byte) ((tsMs >>> 16) & 0xFF);
        wire[14] = (byte) ((tsMs >>> 8) & 0xFF);
        wire[15] = (byte) (tsMs & 0xFF);
        if (safeLen > 0) {
            System.arraycopy(payload, 0, wire, HEADER_BYTES, safeLen);
        }
        return wire;
    }

    private void writePacketImmediate(byte[] wireBytes) throws IOException {
        OutputStream out = rawSocketOut;
        if (out == null) throw new IOException("Mirror socket closed");
        out.write(wireBytes, 0, wireBytes.length);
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
        synchronized (txQueueLock) {
            controlTxQueue.clear();
            videoTxQueue.clear();
            audioTxQueue.clear();
            txQueueLock.notifyAll();
        }
        try {
            if (rawSocketOut != null) {
                writePacketImmediate(packFrame(TYPE_BYE, 0, 0, elapsedMs(), new byte[0]));
            }
        } catch (IOException | RuntimeException ignored) {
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
        rawSocketOut = null;
        releaseLowLatencyWifiLock();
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
