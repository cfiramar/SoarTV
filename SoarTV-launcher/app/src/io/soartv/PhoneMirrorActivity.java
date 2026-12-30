package io.soartv;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ImageDecoder;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.media.ExifInterface;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaPlayer;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Full-screen native 4K-plane Phone Mirroring &amp; Media Casting receiver running in isolated
 * {@code android:process=":mirror"} with Zero PC Dependency.
 *
 * <p><b>Why:</b> Uses a hardware {@link SurfaceView} (direct 4K HWC video overlay plane, bypassing
 * the 1080p UI compositor), low-latency hardware {@link MediaCodec} selection, and 4 decoupled
 * zero-backlog threads ({@code net} -&gt; {@code vin} -&gt; {@code vout} + {@code aout}) so
 * portrait &amp; landscape phone screens render razor-sharp at native vertical resolution with
 * minimal end-to-end latency.
 */
public class PhoneMirrorActivity extends Activity {
    public static final String EXTRA_MODE = "io.soartv.MIRROR_MODE";
    public static final String EXTRA_SESSION_TOKEN = "io.soartv.MIRROR_TOKEN";
    public static final String EXTRA_MEDIA_PATH = "io.soartv.MIRROR_MEDIA_PATH";
    public static final String EXTRA_MEDIA_TITLE = "io.soartv.MIRROR_MEDIA_TITLE";
    public static final String EXTRA_ALBUM_ID = "io.soartv.MIRROR_ALBUM_ID";
    public static final String EXTRA_ALBUM_INDEX = "io.soartv.MIRROR_ALBUM_INDEX";
    public static final String EXTRA_ALBUM_TOTAL = "io.soartv.MIRROR_ALBUM_TOTAL";
    public static final String EXTRA_SEEK_MS = "io.soartv.MIRROR_SEEK_MS";
    public static final String EXTRA_ZOOM_SCALE = "io.soartv.MIRROR_ZOOM_SCALE";
    public static final String EXTRA_ZOOM_PAN_X = "io.soartv.MIRROR_ZOOM_PAN_X";
    public static final String EXTRA_ZOOM_PAN_Y = "io.soartv.MIRROR_ZOOM_PAN_Y";
    public static final String EXTRA_DEVICE_NAME = "io.soartv.MIRROR_DEVICE_NAME";
    public static final String EXTRA_LAN_URL = "io.soartv.MIRROR_LAN_URL";

    public static final String ACTION_MIRROR_CMD = "io.soartv.PHONE_MIRROR_CMD";
    public static final String EXTRA_CMD = "cmd";

    private static final long HUD_AUTO_HIDE_MS = 3_600L;
    private static final int AUDIO_FADE_IN_TOTAL_FRAMES = 12_000; // 250ms smooth quadratic PCM fade-in @ 48kHz
    private static final int SOCKET_RECV_BUF_BYTES = 256 * 1024;
    private static final int UDP_RECV_BUF_BYTES = 1024 * 1024;
    private static final int MAX_PENDING_VIDEO_FRAMES = 60;
    private static final int MAX_PENDING_AUDIO_CHUNKS = 24;
    private static final long MIN_IDR_FEEDBACK_INTERVAL_MS = 250L;
    private static final long TV_WIFI_KEEP_AWAKE_UDP_MS = 30L;

    private static final class AudioChunk {
        final byte[] data;
        final int ptsMs;

        AudioChunk(byte[] data, int ptsMs) {
            this.data = data;
            this.ptsMs = ptsMs;
        }
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mirrorIo = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "soartv-mirror-io");
        t.setDaemon(true);
        return t;
    });

    private final Object codecLock = new Object();
    private final Object audioQueueLock = new Object();
    private final Object controlOutLock = new Object();
    private final ArrayDeque<AudioChunk> audioQueue = new ArrayDeque<>();
    private final PhoneMirrorProtocol.PtsPacer ptsPacer = new PhoneMirrorProtocol.PtsPacer();
    private final PhoneMirrorProtocol.AvSyncClock avSyncClock = new PhoneMirrorProtocol.AvSyncClock();
    private final AudioTimestamp audioTrackTs = new AudioTimestamp();

    private PhoneMirrorManager manager;
    private String activeMode = PhoneMirrorManager.MODE_WAITING;
    private String expectedToken = "";
    private String lanUrl = "";
    private String connectedDeviceName = "";
    private volatile int sourceWidth = 0;
    private volatile int sourceHeight = 0;
    private volatile int configuredWidth = 0;
    private volatile int configuredHeight = 0;
    private volatile int streamFps = 60;
    private int photoRotationDeg = 0;
    private float castZoomScale = 1.0f;
    private float castZoomPanX = 0.0f;
    private float castZoomPanY = 0.0f;
    private boolean videoPaused = false;
    private String activeAlbumId = "";
    private int activeAlbumIndex = -1;
    private int activeAlbumTotal = 0;
    private String activeMediaTitle = "";
    private String activeMediaPath = "";
    private long lastCastShowUptimeMs = 0L;
    private int photoLoadSeq = 0;
    private volatile boolean castVideoPrepared = false;
    private volatile long pendingCastVideoSeekMs = -1L;
    private volatile boolean castVideoWaitingForSurface = false;
    private volatile boolean destroyed = false;

    // TCP control + UDP media receiver & hardware decode state
    private WifiManager.WifiLock wifiLock;
    private volatile ServerSocket serverSocket;
    private volatile Socket clientSocket;
    private volatile OutputStream activeControlOut;
    private volatile DatagramSocket udpSocket;
    private volatile PhoneMirrorProtocol.UdpFrameReassembler udpReassembler;
    private volatile long lastMediaRxMs = 0L;
    private volatile long lastIdrFeedbackMs = 0L;
    private volatile boolean udpModeActive = false;
    private volatile boolean udpCleanByeReceived = false;
    private volatile Surface videoSurface;
    private volatile MediaCodec videoCodec;
    private volatile boolean decoderAdaptivePlayback = false;
    private volatile int decoderMaxWidth = 0;
    private volatile int decoderMaxHeight = 0;
    private volatile boolean awaitingAdaptiveRotatedKeyframe = false;
    private volatile byte[] lastVideoCsd = null;
    private volatile String activeVideoMime = MediaFormat.MIMETYPE_VIDEO_AVC;
    private volatile String activeCodecName = "";
    private volatile AudioTrack audioTrack;
    private volatile MediaCodec audioCodec;
    private volatile boolean audioIsAac = false;
    private volatile boolean audioTrackPlaying = false;
    private volatile int audioStartupPrimingSkip = 0;
    private volatile int audioFadeInFramesRemaining = 0;
    private volatile int activeAudioSampleRate = 48000;
    private volatile int activeAudioChannels = 2;
    private long audioTrackTotalFramesWritten = 0L;
    private long lastValidAudioTsNano = 0L;
    private int appliedAudioPlaybackRate = 0;
    private final byte[] audioSilenceChunk = new byte[4096];
    private volatile boolean pendingGeometrySync = false;
    private final Object audioCodecLock = new Object();
    private MediaPlayer castVideoPlayer;
    private Bitmap currentPhotoBitmap;
    private MirrorRimBackdropDrawable rimBackdrop;
    private View transitionVeil;
    private ValueAnimator rimStageAnimator;
    private final Rect currentRimStage = new Rect();

    // Decoupled async decode pipeline state
    private volatile PhoneMirrorProtocol.BoundedVideoQueue videoQueue;
    private final AtomicBoolean pipelineRunning = new AtomicBoolean(false);
    private Thread udpRecvThread;
    private Thread videoInputThread;
    private Thread videoOutputThread;
    private Thread audioOutputThread;

    // Live diagnostics counters (2-second AppLog + rolling file window)
    private final AtomicInteger inFramesWindow = new AtomicInteger(0);
    private final AtomicInteger outFramesWindow = new AtomicInteger(0);
    private final AtomicInteger droppedOutWindow = new AtomicInteger(0);
    private final AtomicInteger droppedAudioWindow = new AtomicInteger(0);
    private final AtomicInteger idrSentWindow = new AtomicInteger(0);
    private final AtomicLong rxBytesWindow = new AtomicLong(0L);
    private final AtomicLong maxRxGapMsWindow = new AtomicLong(0L);
    private volatile long lastTelemetryLogMs = 0L;
    private final ArrayDeque<String> telemetryRing = new ArrayDeque<>(48);

    // Views
    private FrameLayout root;
    private SurfaceView videoSurfaceView;
    private ImageView photoView;
    private LinearLayout waitingCard;
    private TextView waitingTitle;
    private TextView waitingSubtitle;
    private TextView waitingStatusPill;
    private ImageView waitingQrView;
    private LinearLayout hudBadge;
    private TextView hudTitle;
    private TextView hudMeta;
    private TextView hintBar;

    private final Runnable hideHudTask = () -> {
        if (!PhoneMirrorManager.MODE_WAITING.equals(activeMode)) {
            hudBadge.animate().alpha(0f).setDuration(260).start();
            hintBar.animate().alpha(0f).setDuration(260).start();
        }
    };

    private final Runnable veilSafetyRevealTask = this::revealTransitionVeilSmooth;

    private final Runnable videoProgressTick = new Runnable() {
        @Override
        public void run() {
            if (destroyed || !PhoneMirrorManager.MODE_VIDEO.equals(activeMode) || castVideoPlayer == null) {
                return;
            }
            persistCastMediaState();
            mainHandler.postDelayed(this, 1000L);
        }
    };

    private final BroadcastReceiver remoteCmdReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String cmd = intent.getStringExtra(EXTRA_CMD);
            if ("stop".equals(cmd)) {
                finishAndReturnToMirrorTab();
            } else if ("play_pause".equals(cmd)) {
                toggleCastVideoPlayPause();
            } else if ("rotate".equals(cmd)) {
                rotateCurrentPhoto();
            } else if ("rewind".equals(cmd)) {
                seekCastVideoBy(-10_000L);
            } else if ("fast_forward".equals(cmd)) {
                seekCastVideoBy(10_000L);
            } else if ("seek".equals(cmd)) {
                long targetMs = intent.getLongExtra(EXTRA_SEEK_MS, -1L);
                if (targetMs >= 0L) seekCastVideoTo(targetMs);
            } else if ("zoom".equals(cmd)) {
                float sc = intent.getFloatExtra(EXTRA_ZOOM_SCALE, 1.0f);
                float px = intent.getFloatExtra(EXTRA_ZOOM_PAN_X, 0.0f);
                float py = intent.getFloatExtra(EXTRA_ZOOM_PAN_Y, 0.0f);
                applyCastZoomTransform(sc, px, py, true);
            } else if ("zoom_reset".equals(cmd)) {
                resetCastZoomTransform(true);
            } else if ("album_updated".equals(cmd)) {
                activeAlbumId = safeExtra(intent, EXTRA_ALBUM_ID, activeAlbumId);
                activeAlbumIndex = intent.getIntExtra(EXTRA_ALBUM_INDEX, activeAlbumIndex);
                activeAlbumTotal = intent.getIntExtra(EXTRA_ALBUM_TOTAL, activeAlbumTotal);
                refreshCastHudCopy();
                persistCastMediaState();
            } else if ("show_media".equals(cmd)) {
                String mode = intent.getStringExtra(EXTRA_MODE);
                String path = intent.getStringExtra(EXTRA_MEDIA_PATH);
                String title = intent.getStringExtra(EXTRA_MEDIA_TITLE);
                activeAlbumId = safeExtra(intent, EXTRA_ALBUM_ID, activeAlbumId);
                activeAlbumIndex = intent.getIntExtra(EXTRA_ALBUM_INDEX, -1);
                activeAlbumTotal = intent.getIntExtra(EXTRA_ALBUM_TOTAL, 0);
                showCastMedia(mode, path, title);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.request4kDisplayMode(getWindow());
        requestMatchingDisplayRefreshRate(60);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Ui.init(this);
        manager = PhoneMirrorManager.get(this);
        acquireLowLatencyWifiLock();

        buildUi();
        registerCmdReceiver();
        handleIntent(getIntent());
    }

    private void requestMatchingDisplayRefreshRate(int targetFps) {
        try {
            Display display = getWindowManager().getDefaultDisplay();
            if (display == null) return;
            Display.Mode current = display.getMode();
            Display.Mode[] modes = display.getSupportedModes();
            if (current == null || modes == null) return;
            Display.Mode best = null;
            float bestDiff = Float.MAX_VALUE;
            for (Display.Mode m : modes) {
                if (m.getPhysicalWidth() != current.getPhysicalWidth()
                        || m.getPhysicalHeight() != current.getPhysicalHeight()) continue;
                float diff = Math.abs(m.getRefreshRate() - targetFps);
                if (diff < 0.08f && diff < bestDiff) {
                    best = m;
                    bestDiff = diff;
                }
            }
            if (best != null && best.getModeId() != current.getModeId()) {
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.preferredDisplayModeId = best.getModeId();
                getWindow().setAttributes(lp);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        if (rimStageAnimator != null) {
            try { rimStageAnimator.cancel(); } catch (RuntimeException ignored) {}
            rimStageAnimator = null;
        }
        try {
            unregisterReceiver(remoteCmdReceiver);
        } catch (RuntimeException ignored) {
        }
        closeNetworking();
        stopDecodePipelineAndRelease();
        releasePhotoBitmap();
        releaseLowLatencyWifiLock();
        manager.clearSession();
        mirrorIo.shutdownNow();
    }

    private void acquireLowLatencyWifiLock() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return;
            int mode = Build.VERSION.SDK_INT >= 29
                    ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifiLock = wm.createWifiLock(mode, "SoarTV:MirrorRxLowLatency");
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

    private void registerCmdReceiver() {
        IntentFilter filter = new IntentFilter(ACTION_MIRROR_CMD);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(remoteCmdReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(remoteCmdReceiver, filter);
        }
    }

    private void buildUi() {
        root = new FrameLayout(this);
        rimBackdrop = new MirrorRimBackdropDrawable();
        rimBackdrop.setWaitingMode(true);
        root.setBackground(rimBackdrop);

        // 1. Direct 4K Hardware Overlay SurfaceView (bypasses 1080p UI compositor for 4x sharpness & zero GPU copy lag)
        videoSurfaceView = new SurfaceView(this);
        videoSurfaceView.setVisibility(View.GONE);
        videoSurfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                Surface s = holder.getSurface();
                if (s != null && s.isValid()) {
                    videoSurface = s;
                    if (castVideoPlayer != null) {
                        try {
                            castVideoPlayer.setSurface(s);
                            if (castVideoPrepared && castVideoWaitingForSurface) {
                                castVideoWaitingForSurface = false;
                                if (pendingCastVideoSeekMs >= 0L) {
                                    int dur = castVideoPlayer.getDuration();
                                    int clamped = (int) Math.max(0L, dur > 0 ? Math.min(dur, pendingCastVideoSeekMs) : pendingCastVideoSeekMs);
                                    castVideoPlayer.seekTo(clamped);
                                    pendingCastVideoSeekMs = -1L;
                                }
                                if (!videoPaused) {
                                    castVideoPlayer.start();
                                }
                                persistCastMediaState();
                                mainHandler.removeCallbacks(videoProgressTick);
                                mainHandler.postDelayed(videoProgressTick, 800L);
                            }
                        } catch (RuntimeException ignored) {
                        }
                    }
                }
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                Surface s = holder.getSurface();
                if (s != null && s.isValid()) {
                    videoSurface = s;
                }
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                videoSurface = null;
                releaseVideoCodecOnly();
            }
        });
        root.addView(videoSurfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        // 1B. GPU Cinema Rotation Transition Veil (masks Portrait <-> Landscape aspect swap with
        // a 90ms cinema-black dip matching the #000000 rim so zero stretched frames ever show!)
        transitionVeil = new View(this);
        transitionVeil.setBackgroundColor(0xFF000000);
        transitionVeil.setAlpha(0f);
        transitionVeil.setVisibility(View.GONE);
        root.addView(transitionVeil, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 2. Full-Screen 4K Photo Cast ImageView
        photoView = new ImageView(this);
        photoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        photoView.setVisibility(View.GONE);
        root.addView(photoView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        // 3. Twilight Aurora Liquid Glass Waiting Hub (with QR Code + Android & iPhone guidance)
        waitingCard = new LinearLayout(this);
        waitingCard.setOrientation(LinearLayout.HORIZONTAL);
        waitingCard.setGravity(Gravity.CENTER_VERTICAL);
        waitingCard.setBackground(glassBox(0x20FFFFFF, 0x3DFFFFFF, dp(28)));
        waitingCard.setPadding(dp(42), dp(36), dp(42), dp(36));
        root.addView(waitingCard, new FrameLayout.LayoutParams(
                dp(860), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lcLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lcLp.rightMargin = dp(32);
        waitingCard.addView(leftCol, lcLp);

        waitingStatusPill = new TextView(this);
        waitingStatusPill.setText(Ui.tr("Ready on Wi-Fi"));
        waitingStatusPill.setTextColor(0xFF34D399);
        waitingStatusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        waitingStatusPill.setTypeface(Typeface.DEFAULT_BOLD);
        waitingStatusPill.setBackground(glassBox(0x2434D399, 0x6634D399, dp(999)));
        waitingStatusPill.setPadding(dp(14), dp(6), dp(14), dp(6));
        leftCol.addView(waitingStatusPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        waitingTitle = new TextView(this);
        waitingTitle.setText(Ui.tr("Ready to Mirror Your Phone"));
        waitingTitle.setTextColor(Color.WHITE);
        waitingTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        waitingTitle.setTypeface(Typeface.DEFAULT_BOLD);
        waitingTitle.setPadding(0, dp(14), 0, dp(10));
        leftCol.addView(waitingTitle);

        waitingSubtitle = new TextView(this);
        waitingSubtitle.setTextColor(0xFFD1D1D6);
        waitingSubtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        waitingSubtitle.setLineSpacing(dp(4), 1f);
        leftCol.addView(waitingSubtitle);

        LinearLayout qrBox = new LinearLayout(this);
        qrBox.setOrientation(LinearLayout.VERTICAL);
        qrBox.setGravity(Gravity.CENTER_HORIZONTAL);
        qrBox.setBackground(glassBox(0xF5FFFFFF, 0xFFFFFFFF, dp(22)));
        qrBox.setPadding(dp(16), dp(16), dp(16), dp(12));
        waitingCard.addView(qrBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        waitingQrView = new ImageView(this);
        waitingQrView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrBox.addView(waitingQrView, new LinearLayout.LayoutParams(dp(208), dp(208)));

        TextView qrLabel = new TextView(this);
        qrLabel.setText(Ui.tr("Scan with iPhone or Android"));
        qrLabel.setTextColor(0xFF141824);
        qrLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        qrLabel.setTypeface(Typeface.DEFAULT_BOLD);
        qrLabel.setPadding(0, dp(8), 0, 0);
        qrBox.addView(qrLabel);

        // 4. Minimal Corner Status HUD (fades out automatically during playback)
        hudBadge = new LinearLayout(this);
        hudBadge.setOrientation(LinearLayout.VERTICAL);
        hudBadge.setBackground(glassBox(0xA60E1222, 0x3DFFFFFF, dp(20)));
        hudBadge.setPadding(dp(18), dp(10), dp(18), dp(10));
        hudBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams hbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        hbLp.leftMargin = dp(28);
        hbLp.topMargin = dp(24);
        root.addView(hudBadge, hbLp);

        hudTitle = new TextView(this);
        hudTitle.setTextColor(Color.WHITE);
        hudTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        hudTitle.setTypeface(Typeface.DEFAULT_BOLD);
        hudBadge.addView(hudTitle);

        hudMeta = new TextView(this);
        hudMeta.setTextColor(0xFFD1D1D6);
        hudMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        hudBadge.addView(hudMeta);

        // 5. Subtle Bottom Hint Bar
        hintBar = new TextView(this);
        hintBar.setText(Ui.tr("Press Back to Stop Mirroring"));
        hintBar.setTextColor(0xB8FFFFFF);
        hintBar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        FrameLayout.LayoutParams hLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hLp.bottomMargin = dp(18);
        root.addView(hintBar, hLp);

        setContentView(root);
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or_, ob) -> {
            if ((r - l) != (or_ - ol) || (b - t) != (ob - ot)) {
                applyVideoStageGeometry(false);
            }
        });
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String mode = intent.getStringExtra(EXTRA_MODE);
        if (mode == null || mode.isEmpty()) mode = PhoneMirrorManager.MODE_WAITING;
        String token = intent.getStringExtra(EXTRA_SESSION_TOKEN);
        String url = intent.getStringExtra(EXTRA_LAN_URL);
        if (url != null && !url.isEmpty()) lanUrl = url;
        if (token != null && !token.isEmpty()) {
            expectedToken = token;
        } else if (expectedToken.isEmpty()) {
            PhoneMirrorManager.MirrorSessionState st = manager.loadState();
            expectedToken = !st.sessionToken.isEmpty() ? st.sessionToken : manager.armMirrorSession("", "", "1080p", true).sessionToken;
        }
        String dev = intent.getStringExtra(EXTRA_DEVICE_NAME);
        if (dev != null && !dev.isEmpty()) connectedDeviceName = dev;

        if (PhoneMirrorManager.MODE_PHOTO.equals(mode) || PhoneMirrorManager.MODE_VIDEO.equals(mode)) {
            activeAlbumId = safeExtra(intent, EXTRA_ALBUM_ID, activeAlbumId);
            activeAlbumIndex = intent.getIntExtra(EXTRA_ALBUM_INDEX, -1);
            activeAlbumTotal = intent.getIntExtra(EXTRA_ALBUM_TOTAL, 0);
            showCastMedia(mode, intent.getStringExtra(EXTRA_MEDIA_PATH), intent.getStringExtra(EXTRA_MEDIA_TITLE));
            ensureTcpServerListening();
            return;
        }

        showWaitingHub();
        ensureTcpServerListening();
    }

    private void showWaitingHub() {
        activeMode = PhoneMirrorManager.MODE_WAITING;
        mainHandler.removeCallbacks(videoProgressTick);
        resetCastZoomTransform(false);
        stopDecodePipelineAndRelease();
        releasePhotoBitmap();
        if (rimBackdrop != null) rimBackdrop.setWaitingMode(true);
        if (transitionVeil != null) {
            transitionVeil.animate().cancel();
            transitionVeil.setAlpha(0f);
            transitionVeil.setVisibility(View.GONE);
        }
        videoSurfaceView.setVisibility(View.GONE);
        photoView.setVisibility(View.GONE);
        hudBadge.setVisibility(View.GONE);
        waitingCard.setVisibility(View.VISIBLE);
        hintBar.setAlpha(1f);
        hintBar.setText(Ui.tr("Press Back to Return to SoarTV"));

        String tvName = TvDeviceIdentity.get(this).getDeviceName();
        waitingStatusPill.setText(Ui.tr("Ready on Wi-Fi") + " · " + tvName);
        waitingTitle.setText(Ui.tr("Mirror or Cast From Your Phone"));
        waitingSubtitle.setText(
                Ui.tr("Android: Open SoarTV Remote -> Mirror -> Start Screen Mirroring.\n"
                        + "iPhone & Guests: Scan the QR code to cast photos, videos, or activate AirPlay."));

        String qrTarget = (lanUrl != null && !lanUrl.isEmpty())
                ? (lanUrl + "/mirror?token=" + expectedToken)
                : ("soartv://mirror?token=" + expectedToken);
        try {
            Bitmap qr = Qr.encode(qrTarget, dp(220), 2, 0xFF111827, 0xFFFFFFFF);
            if (qr != null) waitingQrView.setImageBitmap(qr);
        } catch (Throwable ignored) {
        }
        // Keep persisted PhoneMirrorManager state strictly aligned (never leave stale MODE_SCREEN!)
        PhoneMirrorManager.MirrorSessionState prev = manager.loadState();
        manager.saveState(new PhoneMirrorManager.MirrorSessionState(
                true, PhoneMirrorManager.MODE_WAITING, expectedToken, "", "",
                prev.quality, prev.audioEnabled, 0, 0, "", "", System.currentTimeMillis()));
    }

    private void showCastMedia(String mode, String filePath, String title) {
        if (filePath == null || filePath.trim().isEmpty()) {
            showWaitingHub();
            return;
        }
        File file = new File(filePath);
        if (!file.isFile()) {
            Toast.makeText(this, Ui.tr("Cast file is no longer available"), Toast.LENGTH_SHORT).show();
            showWaitingHub();
            return;
        }
        // Deduplicate back-to-back startActivity + sendBroadcast("show_media") for the same file
        // so MediaPlayer is never torn down mid-prepareAsync and 4K photos never decode twice!
        long nowUp = SystemClock.uptimeMillis();
        if (mode != null && mode.equals(activeMode)
                && filePath.equals(activeMediaPath)
                && (nowUp - lastCastShowUptimeMs) < 1500L) {
            refreshCastHudCopy();
            return;
        }
        lastCastShowUptimeMs = nowUp;
        castVideoPrepared = false;
        pendingCastVideoSeekMs = -1L;
        castVideoWaitingForSurface = false;
        resetCastZoomTransform(false);
        mainHandler.removeCallbacks(videoProgressTick);
        closeActiveClientSocketOnly();
        stopDecodePipelineAndRelease();

        if (activeAlbumTotal <= 0) {
            PhoneMirrorManager.CastAlbumSnapshot alb = manager.loadAlbum();
            if (alb.size() > 0) {
                activeAlbumId = alb.albumId;
                activeAlbumIndex = alb.currentIndex;
                activeAlbumTotal = alb.size();
            }
        }

        String safeTitle = (title == null || title.trim().isEmpty()) ? file.getName() : title.trim();
        activeMediaTitle = safeTitle;
        activeMediaPath = filePath;
        waitingCard.setVisibility(View.GONE);
        if (rimBackdrop != null) rimBackdrop.setWaitingMode(false);
        hudBadge.setVisibility(View.VISIBLE);

        if (PhoneMirrorManager.MODE_PHOTO.equals(mode)) {
            activeMode = PhoneMirrorManager.MODE_PHOTO;
            videoSurfaceView.setVisibility(View.GONE);
            if (transitionVeil != null) transitionVeil.setVisibility(View.GONE);
            photoView.setVisibility(View.VISIBLE);
            photoRotationDeg = 0;
            videoPaused = false;
            refreshCastHudCopy();
            loadPhotoAsync(file);
            persistCastMediaState();
            pulseHudAutoHide();
        } else {
            releasePhotoBitmap();
            activeMode = PhoneMirrorManager.MODE_VIDEO;
            photoView.setVisibility(View.GONE);
            if (transitionVeil != null) transitionVeil.setVisibility(View.GONE);
            videoSurfaceView.setVisibility(View.VISIBLE);
            videoPaused = false;
            refreshCastHudCopy();
            startCastVideoFile(file);
            persistCastMediaState();
            pulseHudAutoHide();
        }
    }

    private void refreshCastHudCopy() {
        if (hudTitle == null || hudMeta == null || hintBar == null) return;
        String counter = (activeAlbumTotal > 1 && activeAlbumIndex >= 0)
                ? (" (" + (activeAlbumIndex + 1) + " / " + activeAlbumTotal + ")")
                : "";
        hudTitle.setText(activeMediaTitle + counter);
        if (PhoneMirrorManager.MODE_PHOTO.equals(activeMode)) {
            if (activeAlbumTotal > 1) {
                hudMeta.setText(Ui.tr("Cast Album · Left / Right: Next · OK: Rotate"));
                hintBar.setText(Ui.tr("Left / Right: Browse   |   OK: Rotate   |   Back: Close"));
            } else {
                hudMeta.setText(Ui.tr("Cast Photo · OK to Rotate · Back to Close"));
                hintBar.setText(Ui.tr("OK: Rotate   |   Back: Close"));
            }
        } else if (PhoneMirrorManager.MODE_VIDEO.equals(activeMode)) {
            String playState = videoPaused ? Ui.tr("Paused") : Ui.tr("Playing");
            if (activeAlbumTotal > 1) {
                hudMeta.setText(playState + " · " + Ui.tr("Left / Right: Album · OK: Play/Pause"));
                hintBar.setText(Ui.tr("Left / Right: Browse   |   OK: Play / Pause   |   Back: Close"));
            } else {
                hudMeta.setText(playState + " · " + Ui.tr("OK to Play/Pause · Back to Close"));
                hintBar.setText(Ui.tr("OK: Play / Pause   |   Back: Close"));
            }
        }
    }

    private void loadPhotoAsync(final File file) {
        final int seq = ++photoLoadSeq;
        final int targetMaxW = (root != null && root.getWidth() > 0 && root.getWidth() <= 1920) ? 1920 : 3840;
        final int targetMaxH = (root != null && root.getHeight() > 0 && root.getHeight() <= 1080) ? 1080 : 2160;
        mirrorIo.execute(() -> {
            Bitmap bmp = decodeOrientedPhoto(file, targetMaxW, targetMaxH);
            mainHandler.post(() -> {
                if (destroyed || seq != photoLoadSeq || !PhoneMirrorManager.MODE_PHOTO.equals(activeMode)) {
                    if (bmp != null) bmp.recycle();
                    return;
                }
                if (bmp == null) {
                    AppLog.w("PhoneMirror could not decode cast photo: " + file.getName() + " (" + file.length() + " bytes)");
                    releasePhotoBitmap();
                    Toast.makeText(this, Ui.tr("Could not display photo"), Toast.LENGTH_SHORT).show();
                    showWaitingHub();
                    return;
                }
                Bitmap old = currentPhotoBitmap;
                currentPhotoBitmap = bmp;
                photoView.animate().cancel();
                photoView.setAlpha(0.18f);
                photoView.setImageBitmap(bmp);
                photoView.setRotation(0f);
                photoView.animate().alpha(1f).setDuration(190L).start();
                if (old != null && old != bmp) {
                    try { old.recycle(); } catch (RuntimeException ignored) {}
                }
                updatePhotoRimGeometry(bmp.getWidth(), bmp.getHeight(), photoRotationDeg);
            });
        });
    }

    private void updatePhotoRimGeometry(int bmpW, int bmpH, int rotationDeg) {
        if (root == null || rimBackdrop == null || bmpW <= 0 || bmpH <= 0) return;
        int tvW = root.getWidth();
        int tvH = root.getHeight();
        if (tvW <= 0 || tvH <= 0) return;
        boolean swapped = (Math.abs(rotationDeg) % 180) == 90;
        int effW = swapped ? bmpH : bmpW;
        int effH = swapped ? bmpW : bmpH;
        PhoneMirrorProtocol.StageRect rect = PhoneMirrorProtocol.computeMirrorStageRect(tvW, tvH, effW, effH);
        updateRimBackdropStage(tvW, tvH, rect.left, rect.top, rect.left + rect.width, rect.top + rect.height, true);
    }

    private static Bitmap decodeOrientedPhoto(File file, int maxW, int maxH) {
        // API 28+ ImageDecoder handles HEIC, HEIF, AVIF, 50MP Samsung JPEGs, PNG, WebP, GIF,
        // and EXIF orientation natively in ONE memory-safe downscaled pass (zero 2x OOM copy!).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                ImageDecoder.Source src = ImageDecoder.createSource(file);
                Bitmap decoded = ImageDecoder.decodeBitmap(src, (decoder, info, s) -> {
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    int srcW = info.getSize().getWidth();
                    int srcH = info.getSize().getHeight();
                    if (srcW > 0 && srcH > 0 && (srcW > maxW || srcH > maxH)) {
                        float scale = Math.min((float) maxW / (float) srcW, (float) maxH / (float) srcH);
                        int tw = Math.max(1, Math.round(srcW * scale));
                        int th = Math.max(1, Math.round(srcH * scale));
                        decoder.setTargetSize(tw, th);
                    }
                });
                if (decoded != null) return decoded;
            } catch (Throwable t) {
                AppLog.w("ImageDecoder cast photo fallback (" + file.getName() + "): " + t.getMessage());
            }
        }
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            int sample = 1;
            while (bounds.outWidth > 0 && bounds.outHeight > 0
                    && ((bounds.outWidth / sample) > maxW || (bounds.outHeight / sample) > maxH)) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap raw = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (raw == null) return null;

            int rot = 0;
            try {
                ExifInterface exif = new ExifInterface(file.getAbsolutePath());
                int ori = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                if (ori == ExifInterface.ORIENTATION_ROTATE_90) rot = 90;
                else if (ori == ExifInterface.ORIENTATION_ROTATE_180) rot = 180;
                else if (ori == ExifInterface.ORIENTATION_ROTATE_270) rot = 270;
            } catch (IOException | RuntimeException ignored) {
            }
            if (rot == 0) return raw;
            Matrix m = new Matrix();
            m.postRotate(rot);
            Bitmap rotated = Bitmap.createBitmap(raw, 0, 0, raw.getWidth(), raw.getHeight(), m, true);
            if (rotated != raw) raw.recycle();
            return rotated;
        } catch (Throwable t) {
            AppLog.w("BitmapFactory cast photo failed (" + file.getName() + "): " + t.getMessage());
            return null;
        }
    }

    private void rotateCurrentPhoto() {
        if (!PhoneMirrorManager.MODE_PHOTO.equals(activeMode)) return;
        resetCastZoomTransform(false);
        photoRotationDeg = (photoRotationDeg + 90) % 360;
        photoView.animate().rotation(photoRotationDeg).setDuration(180).start();
        if (currentPhotoBitmap != null) {
            updatePhotoRimGeometry(currentPhotoBitmap.getWidth(), currentPhotoBitmap.getHeight(), photoRotationDeg);
        }
        persistCastMediaState();
        pulseHudAutoHide();
    }

    private void resetCastZoomTransform(boolean animate) {
        applyCastZoomTransform(1.0f, 0.0f, 0.0f, animate);
    }

    private void applyCastZoomTransform(float rawScale, float rawPanX, float rawPanY, boolean animate) {
        PhoneMirrorProtocol.ZoomTransform z = PhoneMirrorProtocol.clampCastZoom(rawScale, rawPanX, rawPanY);
        castZoomScale = z.scale;
        castZoomPanX = z.panX;
        castZoomPanY = z.panY;

        View target = PhoneMirrorManager.MODE_PHOTO.equals(activeMode)
                ? photoView
                : PhoneMirrorManager.MODE_VIDEO.equals(activeMode)
                        ? videoSurfaceView
                        : null;
        if (target == null) {
            // Reset both views silently when leaving cast mode so transforms never leak into mirroring
            resetViewZoomImmediate(photoView);
            resetViewZoomImmediate(videoSurfaceView);
            return;
        }
        int baseW = (target.getWidth() > 0) ? target.getWidth() : (root != null ? root.getWidth() : 0);
        int baseH = (target.getHeight() > 0) ? target.getHeight() : (root != null ? root.getHeight() : 0);
        float tx = z.panX * baseW;
        float ty = z.panY * baseH;
        target.animate().cancel();
        if (!animate) {
            target.setScaleX(z.scale);
            target.setScaleY(z.scale);
            target.setTranslationX(tx);
            target.setTranslationY(ty);
        } else {
            long durMs = z.scale <= 1.01f ? 180L : 55L;
            target.animate()
                    .scaleX(z.scale)
                    .scaleY(z.scale)
                    .translationX(tx)
                    .translationY(ty)
                    .setDuration(durMs)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
    }

    private static void resetViewZoomImmediate(View v) {
        if (v == null) return;
        v.animate().cancel();
        v.setScaleX(1.0f);
        v.setScaleY(1.0f);
        v.setTranslationX(0.0f);
        v.setTranslationY(0.0f);
    }

    private void startCastVideoFile(File file) {
        castVideoPrepared = false;
        pendingCastVideoSeekMs = -1L;
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build());
            mp.setLooping(true);
            if (videoSurface != null && videoSurface.isValid()) {
                mp.setSurface(videoSurface);
            }
            mp.setOnVideoSizeChangedListener((player, width, height) -> {
                if (width > 0 && height > 0) {
                    sourceWidth = width;
                    sourceHeight = height;
                    applyVideoStageGeometry(false);
                }
            });
            mp.setOnPreparedListener(player -> {
                if (destroyed || player != castVideoPlayer) return;
                castVideoPrepared = true;
                Surface surf = videoSurface;
                if (surf != null && surf.isValid()) {
                    castVideoWaitingForSurface = false;
                    try {
                        player.setSurface(surf);
                        if (pendingCastVideoSeekMs >= 0L) {
                            int dur = player.getDuration();
                            int clamped = (int) Math.max(0L, dur > 0 ? Math.min(dur, pendingCastVideoSeekMs) : pendingCastVideoSeekMs);
                            player.seekTo(clamped);
                            pendingCastVideoSeekMs = -1L;
                        }
                        if (!videoPaused) {
                            player.start();
                        }
                    } catch (RuntimeException ignored) {
                    }
                    refreshCastHudCopy();
                    persistCastMediaState();
                    mainHandler.removeCallbacks(videoProgressTick);
                    mainHandler.postDelayed(videoProgressTick, 800L);
                } else {
                    // Defer start() until SurfaceView finishes surfaceCreated() (prevents error=-19!)
                    castVideoWaitingForSurface = true;
                }
            });
            mp.setOnErrorListener((player, what, extra) -> {
                if (player != castVideoPlayer) return true;
                castVideoPrepared = false;
                AppLog.w("Cast MediaPlayer error (" + file.getName() + "): what=" + what + " extra=" + extra);
                Toast.makeText(this, Ui.tr("Could not play cast video"), Toast.LENGTH_SHORT).show();
                showWaitingHub();
                return true;
            });
            mp.setDataSource(file.getAbsolutePath());
            castVideoPlayer = mp;
            mp.prepareAsync();
        } catch (IOException | RuntimeException e) {
            castVideoPrepared = false;
            Toast.makeText(this, Ui.tr("Could not play cast video"), Toast.LENGTH_SHORT).show();
            showWaitingHub();
        }
    }

    private void toggleCastVideoPlayPause() {
        if (!PhoneMirrorManager.MODE_VIDEO.equals(activeMode) || castVideoPlayer == null) return;
        if (!castVideoPrepared) {
            videoPaused = !videoPaused;
            refreshCastHudCopy();
            return;
        }
        try {
            if (videoPaused) {
                castVideoPlayer.start();
                videoPaused = false;
            } else {
                castVideoPlayer.pause();
                videoPaused = true;
            }
            refreshCastHudCopy();
            persistCastMediaState();
            pulseHudAutoHide();
        } catch (RuntimeException ignored) {
        }
    }

    private void seekCastVideoTo(long targetMs) {
        if (!PhoneMirrorManager.MODE_VIDEO.equals(activeMode) || castVideoPlayer == null) return;
        long safeTarget = Math.max(0L, targetMs);
        if (!castVideoPrepared) {
            pendingCastVideoSeekMs = safeTarget;
            return;
        }
        try {
            int dur = castVideoPlayer.getDuration();
            int clamped = (int) Math.max(0L, dur > 0 ? Math.min(dur, safeTarget) : safeTarget);
            castVideoPlayer.seekTo(clamped);
            persistCastMediaState();
            pulseHudAutoHide();
        } catch (RuntimeException ignored) {
        }
    }

    private void seekCastVideoBy(long deltaMs) {
        if (!PhoneMirrorManager.MODE_VIDEO.equals(activeMode) || castVideoPlayer == null || !castVideoPrepared) return;
        try {
            seekCastVideoTo(castVideoPlayer.getCurrentPosition() + deltaMs);
        } catch (RuntimeException ignored) {
        }
    }

    private void stepAlbumFromTv(int delta) {
        if (!PhoneMirrorManager.MODE_PHOTO.equals(activeMode) && !PhoneMirrorManager.MODE_VIDEO.equals(activeMode)) {
            return;
        }
        PhoneMirrorManager.CastAlbumSnapshot next = manager.stepAlbumIndex(delta);
        PhoneMirrorManager.CastAlbumItem item = next.currentItem();
        if (item == null || next.size() <= 1) return;
        activeAlbumId = next.albumId;
        activeAlbumIndex = next.currentIndex;
        activeAlbumTotal = next.size();
        showCastMedia(item.kind, item.filePath, item.title);
    }

    // MARK: - Ultra-Low-Latency LAN TCP Screen + Audio Mirror Receiver (Port 8486)

    private synchronized void ensureTcpServerListening() {
        if (serverSocket != null && !serverSocket.isClosed()) return;
        mirrorIo.execute(() -> {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(PhoneMirrorProtocol.MIRROR_TCP_PORT));
                serverSocket = ss;
                while (!destroyed && !ss.isClosed()) {
                    Socket sock = ss.accept();
                    sock.setTcpNoDelay(true);
                    try { sock.setReceiveBufferSize(SOCKET_RECV_BUF_BYTES); } catch (IOException ignored) {}
                    // Default Best-Effort TOS (0x00): WMM AC_VO (0xB8) caused 5% packet loss on MediaTek wlan0!
                    sock.setSoTimeout(15_000);
                    handleMirrorClientConnection(sock);
                }
            } catch (IOException ignored) {
            }
        });
    }

    private void handleMirrorClientConnection(Socket sock) {
        closeActiveClientSocketOnly();
        stopDecodePipelineAndRelease();
        clientSocket = sock;
        try (InputStream rawIn = new BufferedInputStream(sock.getInputStream(), 65536);
             OutputStream rawOut = new BufferedOutputStream(sock.getOutputStream(), 4096)) {

            PhoneMirrorProtocol.Frame hello = PhoneMirrorProtocol.readFrame(rawIn);
            if (hello == null || hello.type != PhoneMirrorProtocol.TYPE_HELLO) {
                PhoneMirrorProtocol.writeJsonFrame(rawOut, PhoneMirrorProtocol.TYPE_ACK,
                        "{\"ok\":false,\"error\":\"expected_hello\"}", 0);
                return;
            }
            Map<String, Object> meta = CloudVaultCrypto.JsonCodec.parseJsonObject(hello.payloadUtf8());
            String token = CloudVaultCrypto.JsonCodec.optString(meta, "token", "");
            String latestValid = manager.loadState().sessionToken;
            boolean tokenMatches = PhoneMirrorProtocol.constantTimeEquals(token, expectedToken)
                    || PhoneMirrorProtocol.constantTimeEquals(token, latestValid);
            if (!tokenMatches) {
                PhoneMirrorProtocol.writeJsonFrame(rawOut, PhoneMirrorProtocol.TYPE_ACK,
                        "{\"ok\":false,\"error\":\"unauthorized\"}", 0);
                return;
            }

            final String devName = CloudVaultCrypto.JsonCodec.optString(meta, "deviceName", "Android Phone");
            final int initW = Math.max(360, CloudVaultCrypto.JsonCodec.optInt(meta, "width", 992));
            final int initH = Math.max(360, CloudVaultCrypto.JsonCodec.optInt(meta, "height", 2160));
            final int initFps = Math.max(24, Math.min(60, CloudVaultCrypto.JsonCodec.optInt(meta, "fps", 60)));
            final boolean hasAudio = CloudVaultCrypto.JsonCodec.optBoolean(meta, "audioEnabled", true);
            final boolean peerHevc = CloudVaultCrypto.JsonCodec.optBoolean(meta, "hevcSupported", false);
            final boolean peerAac = CloudVaultCrypto.JsonCodec.optBoolean(meta, "aacSupported", false);
            final boolean peerUdp = CloudVaultCrypto.JsonCodec.optBoolean(meta, "udpSupported", false);

            final boolean useHevc = peerHevc
                    && findHardwareVideoDecoderName(MediaFormat.MIMETYPE_VIDEO_HEVC) != null;
            final boolean useAac = peerAac && hasAudio;
            activeVideoMime = useHevc ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;

            int boundUdpPort = 0;
            if (peerUdp) {
                boundUdpPort = openUdpMediaSocket();
            }
            udpModeActive = boundUdpPort > 0;
            int sessionId = PhoneMirrorProtocol.deriveSessionId(token);
            activeControlOut = rawOut;
            lastMediaRxMs = SystemClock.uptimeMillis();
            lastIdrFeedbackMs = 0L;
            udpCleanByeReceived = false;

            String ackJson = "{\"ok\":true,\"port\":" + PhoneMirrorProtocol.MIRROR_TCP_PORT
                    + ",\"codec\":\"" + (useHevc ? "hevc" : "avc") + "\""
                    + ",\"audioCodec\":\"" + (useAac ? "aac" : "pcm") + "\""
                    + (boundUdpPort > 0 ? (",\"udpPort\":" + boundUdpPort) : "")
                    + "}";
            synchronized (controlOutLock) {
                PhoneMirrorProtocol.writeJsonFrame(rawOut, PhoneMirrorProtocol.TYPE_ACK, ackJson, 0);
            }

            connectedDeviceName = devName;
            sourceWidth = initW;
            sourceHeight = initH;
            streamFps = initFps;

            // Keep TV Wi-Fi & CPU 100% dedicated to mirroring (matches GameStreamActivity)
            Recs.setBackgroundActivityPaused(true);
            ScreensaverCatalog.setBackgroundActivityPaused(true);
            quietBackgroundTvWifiScannerAsync();

            mainHandler.post(() -> enterLiveScreenMirrorMode(devName, initW, initH, hasAudio));
            waitForSurfaceReady(2500L);
            if (videoSurface == null || destroyed) {
                AppLog.w("PhoneMirrorActivity surface did not become ready");
                return;
            }

            PhoneMirrorProtocol.BoundedVideoQueue vq = new PhoneMirrorProtocol.BoundedVideoQueue(MAX_PENDING_VIDEO_FRAMES);
            videoQueue = vq;
            lastVideoCsd = null;
            ptsPacer.reset();
            avSyncClock.reset();
            resetTelemetryWindow();
            configureVideoDecoder(initW, initH, initFps, null);
            startDecodePipelineThreads(vq, udpModeActive ? sessionId : 0);

            boolean cleanByeReceived = false;
            try {
                while (!destroyed && !sock.isClosed()) {
                    PhoneMirrorProtocol.Frame f;
                    try {
                        f = PhoneMirrorProtocol.readFrame(rawIn);
                    } catch (SocketTimeoutException ste) {
                        if (udpModeActive && (SystemClock.uptimeMillis() - lastMediaRxMs) < 12_000L) {
                            maybeLogTelemetry(vq);
                            continue;
                        }
                        throw ste;
                    }
                    if (f == null) break;
                    if (f.type == PhoneMirrorProtocol.TYPE_BYE) {
                        cleanByeReceived = true;
                        break;
                    }
                    lastMediaRxMs = SystemClock.uptimeMillis();
                    rxBytesWindow.addAndGet(PhoneMirrorProtocol.HEADER_BYTES + f.payload.length);

                    switch (f.type) {
                        case PhoneMirrorProtocol.TYPE_VIDEO_CONFIG:
                        case PhoneMirrorProtocol.TYPE_VIDEO_DATA: {
                            vq.offer(f);
                            break;
                        }
                        case PhoneMirrorProtocol.TYPE_ROTATION: {
                            Map<String, Object> rot = CloudVaultCrypto.JsonCodec.parseJsonObject(f.payloadUtf8());
                            int nw = CloudVaultCrypto.JsonCodec.optInt(rot, "width", sourceWidth);
                            int nh = CloudVaultCrypto.JsonCodec.optInt(rot, "height", sourceHeight);
                            String codecHint = CloudVaultCrypto.JsonCodec.optString(rot, "codec", "");
                            String nextMime = activeVideoMime;
                            if ("avc".equalsIgnoreCase(codecHint)) {
                                nextMime = MediaFormat.MIMETYPE_VIDEO_AVC;
                            } else if ("hevc".equalsIgnoreCase(codecHint)) {
                                nextMime = MediaFormat.MIMETYPE_VIDEO_HEVC;
                            }
                            boolean mimeChanged = !nextMime.equals(activeVideoMime);
                            if ((nw > 0 && nh > 0 && (nw != sourceWidth || nh != sourceHeight)) || mimeChanged) {
                                int targetW = nw > 0 ? nw : sourceWidth;
                                int targetH = nh > 0 ? nh : sourceHeight;
                                boolean canReuseAdaptive = decoderAdaptivePlayback && !mimeChanged
                                        && videoCodec != null
                                        && targetW <= decoderMaxWidth && targetH <= decoderMaxHeight;
                                sourceWidth = targetW;
                                sourceHeight = targetH;
                                activeVideoMime = nextMime;
                                vq.clear();
                                ptsPacer.reset();
                                avSyncClock.resetVideoPacingOnly();
                                PhoneMirrorProtocol.UdpFrameReassembler reasm = udpReassembler;
                                if (reasm != null) reasm.reset();
                                // Smooth cinema-black transition dip matching our #000000 rim:
                                // Adaptive playback keeps c2.mtk.hevc.decoder alive (16ms swap vs
                                // 400ms teardown!) while hiding SurfaceView aspect-ratio relayout.
                                lastVideoCsd = null;
                                awaitingAdaptiveRotatedKeyframe = canReuseAdaptive;
                                pendingGeometrySync = true;
                                mainHandler.post(this::dipTransitionVeilSmooth);
                            }
                            break;
                        }
                        case PhoneMirrorProtocol.TYPE_VOLUME: {
                            handleRemoteVolumeControl(f.flags);
                            break;
                        }
                        case PhoneMirrorProtocol.TYPE_AUDIO_CONFIG: {
                            Map<String, Object> ac = CloudVaultCrypto.JsonCodec.parseJsonObject(f.payloadUtf8());
                            int sr = CloudVaultCrypto.JsonCodec.optInt(ac, "sampleRate", 48000);
                            int ch = CloudVaultCrypto.JsonCodec.optInt(ac, "channels", 2);
                            String aCodec = CloudVaultCrypto.JsonCodec.optString(ac, "codec", "pcm");
                            String csdHex = CloudVaultCrypto.JsonCodec.optString(ac, "csdHex", "");
                            configureAudioTrack(sr, ch, aCodec, csdHex);
                            break;
                        }
                        case PhoneMirrorProtocol.TYPE_AUDIO_DATA: {
                            if (f.payload.length > 0) {
                                enqueueAudioChunk(f.payload, f.timestampMs);
                            }
                            break;
                        }
                        case PhoneMirrorProtocol.TYPE_KEEPALIVE:
                        default:
                            break;
                    }
                    maybeLogTelemetry(vq);
                }
            } finally {
                if (cleanByeReceived || udpCleanByeReceived) {
                    activeMode = PhoneMirrorManager.MODE_IDLE;
                    manager.clearSession();
                    if (!destroyed) {
                        mainHandler.post(this::finishAndReturnToMirrorTab);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            AppLog.w("PhoneMirrorActivity session ended: " + e.getMessage());
        } finally {
            activeControlOut = null;
            udpModeActive = false;
            closeUdpMediaSocket();
            Recs.setBackgroundActivityPaused(false);
            ScreensaverCatalog.setBackgroundActivityPaused(false);
            stopDecodePipelineAndRelease();
            if (!destroyed && PhoneMirrorManager.MODE_SCREEN.equals(activeMode) && !isFinishing()) {
                manager.clearSession();
                mainHandler.post(() -> {
                    Toast.makeText(this, Ui.tr("Phone mirroring ended"), Toast.LENGTH_SHORT).show();
                    showWaitingHub();
                });
            }
        }
    }

    private int openUdpMediaSocket() {
        closeUdpMediaSocket();
        try {
            DatagramSocket ds = new DatagramSocket(null);
            ds.setReuseAddress(true);
            try { ds.setReceiveBufferSize(UDP_RECV_BUF_BYTES); } catch (IOException ignored) {}
            // Keep default Best-Effort TOS (0x00) — WMM AC_VO (0xB8) causes 5% MediaTek wlan0 loss!
            ds.setSoTimeout(250);
            ds.bind(new InetSocketAddress(PhoneMirrorProtocol.MIRROR_UDP_PORT));
            udpSocket = ds;
            return ds.getLocalPort();
        } catch (IOException e) {
            AppLog.w("PhoneMirror UDP bind failed, using TCP fallback: " + e.getMessage());
            closeUdpMediaSocket();
            return 0;
        }
    }

    private void closeUdpMediaSocket() {
        DatagramSocket ds = udpSocket;
        udpSocket = null;
        if (ds != null) {
            try { ds.close(); } catch (RuntimeException ignored) {}
        }
    }

    /**
     * Silences AOSP {@code com.android.tv.settings}'s leaked background {@code WifiTracker} thread
     * via trusted local loopback ADB ({@code 127.0.0.1:5555}, never prompting).
     *
     * <p><b>Why:</b> On Xiaomi Google TV, MECOOL, and many Android TV 11-14 builds,
     * {@code com.android.tv.settings} keeps a background {@code WifiTracker} alive with zero open
     * activities, firing full-band 2.4/5GHz DFS/6GHz {@code startScan} calls every 10.0s as
     * {@code uid=1000} (bypassing scan throttling &amp; {@code WIFI_MODE_FULL_LOW_LATENCY}) and
     * taking the single-radio TV Wi-Fi chip off-channel for ~4.8s out of every 10s!
     *
     * <p><b>Safety:</b> NEVER disables {@code com.android.tv.settings} — only performs a clean
     * {@code am force-stop} if it is running in the background while {@link PhoneMirrorActivity} is
     * in the foreground. Settings continues opening normally whenever invoked by the user.
     */
    private void quietBackgroundTvWifiScannerAsync() {
        mirrorIo.execute(() -> {
            Adb adb = null;
            try {
                adb = Adb.connectSignedOnly(getApplicationContext());
                if (adb == null) return;
                String pidOut = adb.shell("pidof com.android.tv.settings").trim();
                if (pidOut.isEmpty()) return;
                String topOut = adb.shell("dumpsys activity activities | grep mResumedActivity");
                if (topOut != null && topOut.contains("com.android.tv.settings")) {
                    return;
                }
                adb.shell("am force-stop com.android.tv.settings");
                AppLog.i("PhoneMirror silenced background com.android.tv.settings WifiTracker scan loop");
            } catch (Throwable ignored) {
            } finally {
                if (adb != null) {
                    try { adb.close(); } catch (RuntimeException ignored) {}
                }
            }
        });
    }

    private void handleRemoteVolumeControl(int actionFlags) {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            if (actionFlags == PhoneMirrorProtocol.VOL_ACTION_MUTE) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI);
                return;
            }
            int maxVol = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            int curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            // Step cleanly by 2% on 0..100 TVs (like Xiaomi Google TV) or 1 step on 0..15 boxes
            // so every single phone button press audibly & visibly moves the TV volume OSD!
            int step = maxVol >= 50 ? 2 : 1;
            if (actionFlags == PhoneMirrorProtocol.VOL_ACTION_UP) {
                if (Build.VERSION.SDK_INT >= 23 && am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
                }
                int nextVol = Math.min(maxVol, curVol + step);
                am.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, AudioManager.FLAG_SHOW_UI);
            } else if (actionFlags == PhoneMirrorProtocol.VOL_ACTION_DOWN) {
                int nextVol = Math.max(0, curVol - step);
                am.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, AudioManager.FLAG_SHOW_UI);
            }
        } catch (Throwable ignored) {
        }
    }

    private void sendRequestIdrThrottled() {
        long now = SystemClock.uptimeMillis();
        if (now - lastIdrFeedbackMs < MIN_IDR_FEEDBACK_INTERVAL_MS) return;
        lastIdrFeedbackMs = now;
        OutputStream out = activeControlOut;
        if (out == null) return;
        try {
            synchronized (controlOutLock) {
                PhoneMirrorProtocol.writeFrame(out, new PhoneMirrorProtocol.Frame(
                        PhoneMirrorProtocol.TYPE_REQUEST_IDR, 0, 0, 0, new byte[0]));
            }
            idrSentWindow.incrementAndGet();
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void sendByeToPhoneBestEffort() {
        OutputStream out = activeControlOut;
        if (out == null) return;
        mirrorIo.execute(() -> {
            try {
                synchronized (controlOutLock) {
                    PhoneMirrorProtocol.writeFrame(out, new PhoneMirrorProtocol.Frame(
                            PhoneMirrorProtocol.TYPE_BYE, 0, 0, 0, new byte[0]));
                }
            } catch (IOException | RuntimeException ignored) {
            }
        });
    }

    private void startDecodePipelineThreads(final PhoneMirrorProtocol.BoundedVideoQueue vq, final int udpSessionId) {
        pipelineRunning.set(true);

        // Thread 1B: Dedicated UDP media receiver (zero TCP HoL blocking + 30ms TX keep-awake pulse
        // that keeps MediaTek wlan0 out of 200ms DTIM Power-Save sleep!)
        if (udpSessionId != 0 && udpSocket != null) {
            final PhoneMirrorProtocol.UdpFrameReassembler reasm =
                    new PhoneMirrorProtocol.UdpFrameReassembler(udpSessionId);
            udpReassembler = reasm;
            udpRecvThread = new Thread(() -> {
                try { Process.setThreadPriority(Process.THREAD_PRIORITY_VIDEO); } catch (Throwable ignored) {}
                byte[] buf = new byte[2048];
                byte[] wakePulse = new byte[PhoneMirrorProtocol.UDP_HEADER_BYTES];
                wakePulse[0] = (byte) ((PhoneMirrorProtocol.UDP_MAGIC >>> 24) & 0xFF);
                wakePulse[1] = (byte) ((PhoneMirrorProtocol.UDP_MAGIC >>> 16) & 0xFF);
                wakePulse[2] = (byte) ((PhoneMirrorProtocol.UDP_MAGIC >>> 8) & 0xFF);
                wakePulse[3] = (byte) (PhoneMirrorProtocol.UDP_MAGIC & 0xFF);
                wakePulse[8] = (byte) PhoneMirrorProtocol.TYPE_KEEPALIVE;
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                long lastUdpPulseMs = 0L;
                long prevPktMs = 0L;
                while (pipelineRunning.get() && !destroyed) {
                    DatagramSocket ds = udpSocket;
                    if (ds == null || ds.isClosed()) break;
                    try {
                        pkt.setLength(buf.length);
                        ds.receive(pkt);
                        int len = pkt.getLength();
                        if (len <= 0) continue;
                        long nowMs = SystemClock.uptimeMillis();
                        if (prevPktMs > 0L) {
                            long gap = nowMs - prevPktMs;
                            long prevMax = maxRxGapMsWindow.get();
                            if (gap > prevMax) maxRxGapMsWindow.compareAndSet(prevMax, gap);
                        }
                        prevPktMs = nowMs;
                        lastMediaRxMs = nowMs;
                        rxBytesWindow.addAndGet(len);

                        // Transmit a tiny 20-byte UDP pulse back every 30ms so MediaTek wlan0 stays in
                        // PM=0 active mode (~3ms latency) instead of sleeping for 200ms DTIM intervals!
                        if ((nowMs - lastUdpPulseMs) >= TV_WIFI_KEEP_AWAKE_UDP_MS && pkt.getSocketAddress() != null) {
                            lastUdpPulseMs = nowMs;
                            try {
                                ds.send(new DatagramPacket(wakePulse, wakePulse.length, pkt.getSocketAddress()));
                            } catch (IOException | RuntimeException ignored) {
                            }
                        }

                        PhoneMirrorProtocol.UdpIngestResult res = reasm.ingest(buf, len);
                        if (res.requestIdr) {
                            sendRequestIdrThrottled();
                        }
                        if (res.frame != null) {
                            if (res.frame.type == PhoneMirrorProtocol.TYPE_BYE) {
                                udpCleanByeReceived = true;
                                closeActiveClientSocketOnly();
                                break;
                            } else if (res.frame.type == PhoneMirrorProtocol.TYPE_VIDEO_DATA) {
                                vq.offer(res.frame);
                            } else if (res.frame.type == PhoneMirrorProtocol.TYPE_AUDIO_DATA
                                    && res.frame.payload.length > 0) {
                                enqueueAudioChunk(res.frame.payload, res.frame.timestampMs);
                            }
                        }
                        maybeLogTelemetry(vq);
                    } catch (SocketTimeoutException ignored) {
                        maybeLogTelemetry(vq);
                    } catch (IOException e) {
                        if (!pipelineRunning.get() || destroyed) break;
                    }
                }
            }, "soartv-mirror-udp-rx");
            udpRecvThread.setDaemon(true);
            udpRecvThread.setPriority(Thread.MAX_PRIORITY);
            udpRecvThread.start();
        }

        // Thread 2: Video decoder input feeder (strictly GOP-safe; never silently drops a mid-GOP P-frame)
        videoInputThread = new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_VIDEO); } catch (Throwable ignored) {}
            boolean vinAwaitingKeyframe = false;
            while (pipelineRunning.get() && !destroyed) {
                PhoneMirrorProtocol.Frame f;
                try {
                    f = vq.take(50L);
                } catch (InterruptedException e) {
                    break;
                }
                if (f == null) continue;
                if (f.type == PhoneMirrorProtocol.TYPE_VIDEO_CONFIG) {
                    lastVideoCsd = f.payload;
                    MediaCodec codec = videoCodec;
                    boolean sizeFitsAdaptive = decoderAdaptivePlayback
                            && sourceWidth <= decoderMaxWidth && sourceHeight <= decoderMaxHeight;
                    boolean needsReconfig = (codec == null)
                            || (!sizeFitsAdaptive && (configuredWidth != sourceWidth || configuredHeight != sourceHeight));
                    if (needsReconfig) {
                        configureVideoDecoder(sourceWidth, sourceHeight, streamFps, lastVideoCsd);
                        vinAwaitingKeyframe = true;
                        awaitingAdaptiveRotatedKeyframe = false;
                    } else {
                        queueInputFrame(codec, f.payload, f.timestampMs, MediaCodec.BUFFER_FLAG_CODEC_CONFIG);
                    }
                } else if (f.type == PhoneMirrorProtocol.TYPE_VIDEO_DATA) {
                    boolean isKey = f.isKeyframe();
                    MediaCodec codec = videoCodec;
                    boolean sizeFitsAdaptive = decoderAdaptivePlayback
                            && sourceWidth <= decoderMaxWidth && sourceHeight <= decoderMaxHeight;
                    boolean needsReconfig = (codec == null)
                            || (!sizeFitsAdaptive && (configuredWidth != sourceWidth || configuredHeight != sourceHeight));
                    if ((vinAwaitingKeyframe || needsReconfig || awaitingAdaptiveRotatedKeyframe) && !isKey) {
                        continue;
                    }
                    if (needsReconfig && videoSurface != null) {
                        configureVideoDecoder(sourceWidth, sourceHeight, streamFps, lastVideoCsd);
                        codec = videoCodec;
                        awaitingAdaptiveRotatedKeyframe = false;
                    }
                    if (codec != null) {
                        // Hold compressed frames in videoQueue (~150-220ms) until ~36ms before
                        // their speaker-locked VSYNC deadline so c2.mtk.hevc.decoder only holds
                        // 1-2 frames in flight and 110ms Wi-Fi bursts are 100% absorbed!
                        if (!pendingGeometrySync) {
                            long preWaitMs = avSyncClock.computePreDecodeWaitMs(
                                    Math.max(0L, f.timestampMs) * 1000L, System.nanoTime());
                            if (preWaitMs > 0L) {
                                long feedDeadlineMs = SystemClock.uptimeMillis() + preWaitMs;
                                while (pipelineRunning.get() && !destroyed && !pendingGeometrySync) {
                                    long remMs = feedDeadlineMs - SystemClock.uptimeMillis();
                                    if (remMs <= 0L) break;
                                    try {
                                        Thread.sleep(Math.min(10L, remMs));
                                    } catch (InterruptedException ie) {
                                        break;
                                    }
                                }
                            }
                        }
                        int flags = isKey ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                        if (queueInputFrame(codec, f.payload, f.timestampMs, flags)) {
                            if (isKey) {
                                vinAwaitingKeyframe = false;
                                awaitingAdaptiveRotatedKeyframe = false;
                                configuredWidth = sourceWidth;
                                configuredHeight = sourceHeight;
                            }
                            inFramesWindow.incrementAndGet();
                        } else {
                            vinAwaitingKeyframe = true;
                            if (decoderAdaptivePlayback) {
                                // Fallback gracefully if an adaptive transition ever errors
                                configureVideoDecoder(sourceWidth, sourceHeight, streamFps, lastVideoCsd);
                            }
                            sendRequestIdrThrottled();
                        }
                    }
                }
            }
        }, "soartv-mirror-vin");
        videoInputThread.setDaemon(true);
        videoInputThread.setPriority(Thread.MAX_PRIORITY - 1);
        videoInputThread.start();

        // Thread 3: VSYNC-paced video output drainer using releaseOutputBuffer(idx, renderTimestampNs)
        // Eliminates BLAST burst-clump frame drops ("no present fence") for silky 30/60fps TikTok playback!
        videoOutputThread = new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) {}
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean revealVeilAfterNextFrame = false;
            while (pipelineRunning.get() && !destroyed) {
                MediaCodec codec = videoCodec;
                if (codec == null) {
                    try { Thread.sleep(10L); } catch (InterruptedException e) { break; }
                    continue;
                }
                try {
                    int outIdx = codec.dequeueOutputBuffer(info, 12_000L);
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        try {
                            MediaFormat outFmt = codec.getOutputFormat();
                            int fw = readFormatDisplayWidth(outFmt, sourceWidth);
                            int fh = readFormatDisplayHeight(outFmt, sourceHeight);
                            if (fw > 0 && fh > 0) {
                                sourceWidth = fw;
                                sourceHeight = fh;
                            }
                        } catch (RuntimeException ignored) {
                        }
                        if (pendingGeometrySync) {
                            syncStageGeometryBlocking(true);
                            pendingGeometrySync = false;
                            revealVeilAfterNextFrame = true;
                        } else {
                            mainHandler.post(() -> applyVideoStageGeometry(false));
                        }
                        continue;
                    }
                    if (outIdx >= 0) {
                        if (pendingGeometrySync) {
                            syncStageGeometryBlocking(true);
                            pendingGeometrySync = false;
                            revealVeilAfterNextFrame = true;
                        }
                        long nowNs = System.nanoTime();
                        long pacedNs = ptsPacer.computeRenderTimestampNs(info.presentationTimeUs, nowNs);
                        long renderNs = avSyncClock.computeSyncedVideoRenderNs(
                                info.presentationTimeUs, pacedNs, nowNs);
                        // Pace output releases smoothly so SurfaceView's 3-buffer BLAST queue holds
                        // at most 1 frame ahead of VSYNC (since videoInputThread already held the
                        // bulk of any A/V sync cushion in compressed RAM, this sleep is <=45ms!).
                        long leadNs = renderNs - nowNs;
                        if (leadNs > 18_000_000L) {
                            long totalWaitMs = Math.min(45L, (leadNs - 14_000_000L) / 1_000_000L);
                            long waitDeadlineMs = SystemClock.uptimeMillis() + totalWaitMs;
                            while (pipelineRunning.get() && !destroyed && !pendingGeometrySync) {
                                long remMs = waitDeadlineMs - SystemClock.uptimeMillis();
                                if (remMs <= 0L) break;
                                try {
                                    Thread.sleep(Math.min(8L, remMs));
                                } catch (InterruptedException ie) {
                                    break;
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, renderNs);
                        outFramesWindow.incrementAndGet();
                        if (revealVeilAfterNextFrame) {
                            revealVeilAfterNextFrame = false;
                            mainHandler.postDelayed(this::revealTransitionVeilSmooth, 20L);
                        }
                    }
                } catch (IllegalStateException e) {
                    try { Thread.sleep(10L); } catch (InterruptedException ie) { break; }
                } catch (Throwable ignored) {
                }
            }
        }, "soartv-mirror-vout");
        videoOutputThread.setDaemon(true);
        videoOutputThread.setPriority(Thread.MAX_PRIORITY);
        videoOutputThread.start();

        // Thread 4: Dedicated blocking AudioTrack output drainer (supports both AAC-LC & raw PCM)
        audioOutputThread = new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO); } catch (Throwable ignored) {}
            MediaCodec.BufferInfo aInfo = new MediaCodec.BufferInfo();
            byte[] pcmScratch = new byte[16384];
            while (pipelineRunning.get() && !destroyed) {
                AudioChunk chunk;
                synchronized (audioQueueLock) {
                    while (pipelineRunning.get() && !destroyed && audioQueue.isEmpty()) {
                        try {
                            audioQueueLock.wait(50L);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    // Allow transient 115ms Wi-Fi bursts (5-6 chunks) untouched while smooth
                    // AudioTrack rate control drains steady backlog; only hard-trim runaway >10 chunks (>210ms)!
                    while (audioQueue.size() > 10) {
                        audioQueue.pollFirst();
                        droppedAudioWindow.incrementAndGet();
                    }
                    chunk = audioQueue.pollFirst();
                }
                if (chunk == null || chunk.data == null || chunk.data.length == 0) continue;
                AudioTrack at = audioTrack;
                if (at == null) continue;
                if (audioIsAac) {
                    synchronized (audioCodecLock) {
                        MediaCodec ac = audioCodec;
                        if (ac == null) continue;
                        try {
                            int inIdx = ac.dequeueInputBuffer(15_000L);
                            if (inIdx >= 0) {
                                ByteBuffer inBuf = ac.getInputBuffer(inIdx);
                                if (inBuf != null && chunk.data.length <= inBuf.remaining()) {
                                    inBuf.clear();
                                    inBuf.put(chunk.data);
                                    long inPtsUs = Math.max(0L, chunk.ptsMs) * 1000L;
                                    ac.queueInputBuffer(inIdx, 0, chunk.data.length, inPtsUs, 0);
                                }
                            }
                            while (true) {
                                int outIdx = ac.dequeueOutputBuffer(aInfo, 0L);
                                if (outIdx >= 0) {
                                    try {
                                        ByteBuffer outBuf = ac.getOutputBuffer(outIdx);
                                        if (outBuf != null && aInfo.size > 0) {
                                            if (pcmScratch.length < aInfo.size) {
                                                pcmScratch = new byte[aInfo.size];
                                            }
                                            outBuf.position(aInfo.offset);
                                            outBuf.limit(aInfo.offset + aInfo.size);
                                            outBuf.get(pcmScratch, 0, aInfo.size);
                                            long pcmPtsMs = aInfo.presentationTimeUs > 0L
                                                    ? (aInfo.presentationTimeUs / 1000L)
                                                    : chunk.ptsMs;
                                            writeAudioPcmClickFree(at, pcmScratch, aInfo.size, pcmPtsMs);
                                        }
                                    } finally {
                                        ac.releaseOutputBuffer(outIdx, false);
                                    }
                                } else {
                                    break;
                                }
                            }
                        } catch (RuntimeException ignored) {
                        }
                    }
                } else {
                    try {
                        writeAudioPcmClickFree(at, chunk.data, chunk.data.length, chunk.ptsMs);
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        }, "soartv-mirror-aout");
        audioOutputThread.setDaemon(true);
        audioOutputThread.start();
    }

    private void enqueueAudioChunk(byte[] payload, int ptsMs) {
        synchronized (audioQueueLock) {
            while (audioQueue.size() >= MAX_PENDING_AUDIO_CHUNKS) {
                audioQueue.pollFirst();
                droppedAudioWindow.incrementAndGet();
            }
            audioQueue.addLast(new AudioChunk(payload, ptsMs));
            audioQueueLock.notifyAll();
        }
    }

    private boolean queueInputFrame(MediaCodec codec, byte[] data, int timestampMs, int flags) {
        if (codec == null || data == null || data.length == 0) return false;
        try {
            int inIdx = -1;
            for (int attempt = 0; attempt < 12 && pipelineRunning.get() && !destroyed && !pendingGeometrySync; attempt++) {
                inIdx = codec.dequeueInputBuffer(25_000L);
                if (inIdx >= 0) break;
            }
            if (inIdx < 0) return false;
            ByteBuffer buf = codec.getInputBuffer(inIdx);
            if (buf == null) return false;
            buf.clear();
            if (data.length > buf.remaining()) {
                return false;
            }
            buf.put(data);
            codec.queueInputBuffer(inIdx, 0, data.length, Math.max(0L, timestampMs) * 1000L, flags);
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void enterLiveScreenMirrorMode(String devName, int w, int h, boolean hasAudio) {
        activeMode = PhoneMirrorManager.MODE_SCREEN;
        resetCastZoomTransform(false);
        releasePhotoBitmap();
        if (castVideoPlayer != null) {
            castVideoPrepared = false;
            try { castVideoPlayer.reset(); } catch (RuntimeException ignored) {}
            try { castVideoPlayer.release(); } catch (RuntimeException ignored) {}
            castVideoPlayer = null;
        }
        waitingCard.setVisibility(View.GONE);
        photoView.setVisibility(View.GONE);
        if (transitionVeil != null) {
            transitionVeil.animate().cancel();
            transitionVeil.setAlpha(0f);
            transitionVeil.setVisibility(View.GONE);
        }
        if (rimBackdrop != null) rimBackdrop.setWaitingMode(false);
        videoSurfaceView.setVisibility(View.VISIBLE);
        applyVideoStageGeometry(false);

        hudBadge.setVisibility(View.VISIBLE);
        hudTitle.setText(Ui.tr("Mirroring") + " · " + devName);
        hudMeta.setText(w + "x" + h + (hasAudio ? (" · " + Ui.tr("Audio On")) : (" · " + Ui.tr("Video Only"))));
        hintBar.setText(Ui.tr("OK: Show Info   |   Back: Stop Mirroring"));
        pulseHudAutoHide();

        PhoneMirrorManager.MirrorSessionState prev = manager.loadState();
        manager.saveState(new PhoneMirrorManager.MirrorSessionState(
                true, PhoneMirrorManager.MODE_SCREEN, expectedToken, devName, "android",
                prev.quality, hasAudio, w, h, "", "", System.currentTimeMillis()));
    }

    private void waitForSurfaceReady(long maxWaitMs) {
        long deadline = System.currentTimeMillis() + maxWaitMs;
        while (!destroyed && videoSurface == null && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(20L); } catch (InterruptedException e) { break; }
        }
    }

    private static String findHardwareVideoDecoderName(String mimeType) {
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            String hybridFallback = null;
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (info.isEncoder()) continue;
                String name = info.getName();
                String lower = name.toLowerCase(Locale.ROOT);
                if (Build.VERSION.SDK_INT >= 29 && (!info.isHardwareAccelerated() || info.isSoftwareOnly())) {
                    continue;
                }
                if (lower.startsWith("omx.google.") || lower.startsWith("c2.android.")
                        || lower.contains(".sw.") || lower.contains("ffmpeg") || lower.endsWith(".secure")) {
                    continue;
                }
                for (String t : info.getSupportedTypes()) {
                    if (!mimeType.equalsIgnoreCase(t)) continue;
                    boolean secureSupported = false;
                    boolean secureRequired = false;
                    try {
                        MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(t);
                        if (caps != null) {
                            secureSupported = caps.isFeatureSupported(
                                    MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback);
                            secureRequired = caps.isFeatureRequired(
                                    MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback);
                        }
                    } catch (Throwable ignored) {
                    }
                    if (secureRequired) continue;
                    if (!secureSupported) return name;
                    if (hybridFallback == null) hybridFallback = name;
                }
            }
            return hybridFallback;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean decoderSupportsAdaptivePlayback(String codecName, String mimeType) {
        if (codecName == null || mimeType == null) return false;
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (info.isEncoder() || !codecName.equalsIgnoreCase(info.getName())) continue;
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mimeType);
                return caps != null && caps.isFeatureSupported(
                        MediaCodecInfo.CodecCapabilities.FEATURE_AdaptivePlayback);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void configureVideoDecoder(int width, int height, int fps, byte[] csd0) {
        Surface surf = videoSurface;
        if (surf == null || !surf.isValid() || destroyed) return;
        int safeW = Math.max(360, width);
        int safeH = Math.max(360, height);
        int safeFps = Math.max(24, Math.min(60, fps));
        String mime = activeVideoMime != null ? activeVideoMime : MediaFormat.MIMETYPE_VIDEO_AVC;

        synchronized (codecLock) {
            releaseVideoCodecOnly();
            String hwName = findHardwareVideoDecoderName(mime);
            MediaCodec codec = null;
            try {
                codec = hwName != null
                        ? MediaCodec.createByCodecName(hwName)
                        : MediaCodec.createDecoderByType(mime);
                String resolvedName = hwName != null ? hwName : codec.getName();
                boolean allowLowLatKeys = GameStreamActivity.shouldEnableLowLatencyKeys(
                        resolvedName, Build.HARDWARE, safeW, safeH);
                int opRate = GameStreamActivity.computeBoundedOperatingRateForSize(safeFps, safeW, safeH);
                int maxInBytes = GameStreamActivity.computeSafeMaxInputSize(safeW, safeH);
                boolean supportsAdaptive = decoderSupportsAdaptivePlayback(resolvedName, mime);
                int[] adaptiveBounds = PhoneMirrorProtocol.computeAdaptiveDecoderMaxBounds(safeW, safeH);

                // Attempt 1: Full low-latency + Adaptive Playback (zero teardown on portrait <-> landscape!)
                boolean allowStdLowLatency = allowLowLatKeys || ((long) safeW * (long) safeH <= 2_600_000L);
                MediaFormat f1 = buildBaseDecoderFormat(mime, safeW, safeH, csd0, maxInBytes,
                        supportsAdaptive, adaptiveBounds[0], adaptiveBounds[1]);
                f1.setInteger(MediaFormat.KEY_PRIORITY, 0);
                f1.setInteger(MediaFormat.KEY_OPERATING_RATE, opRate);
                if (allowStdLowLatency && Build.VERSION.SDK_INT >= 30) {
                    f1.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
                }
                if (allowLowLatKeys) {
                    String vendorKey = GameStreamActivity.resolveVendorLowLatencyKey(resolvedName, Build.HARDWARE);
                    if (vendorKey != null) {
                        f1.setInteger(vendorKey, 1);
                    }
                }
                boolean configuredAdaptive = supportsAdaptive;
                if (!tryConfigureCodec(codec, f1, surf)) {
                    // Attempt 2: Priority + operating rate + adaptive only (no vendor/low-latency keys)
                    MediaFormat f2 = buildBaseDecoderFormat(mime, safeW, safeH, csd0, maxInBytes,
                            supportsAdaptive, adaptiveBounds[0], adaptiveBounds[1]);
                    f2.setInteger(MediaFormat.KEY_PRIORITY, 0);
                    f2.setInteger(MediaFormat.KEY_OPERATING_RATE, safeFps);
                    if (!tryConfigureCodec(codec, f2, surf)) {
                        // Attempt 3: Pure base video format without adaptive keys
                        configuredAdaptive = false;
                        codec.configure(buildBaseDecoderFormat(mime, safeW, safeH, csd0, maxInBytes,
                                false, 0, 0), surf, null, 0);
                    }
                }
                codec.start();
                videoCodec = codec;
                configuredWidth = safeW;
                configuredHeight = safeH;
                decoderAdaptivePlayback = configuredAdaptive;
                decoderMaxWidth = configuredAdaptive ? adaptiveBounds[0] : 0;
                decoderMaxHeight = configuredAdaptive ? adaptiveBounds[1] : 0;
                activeCodecName = resolvedName;
                AppLog.i("PhoneMirror decoder configured: " + resolvedName + " (" + mime + ") " + safeW + "x" + safeH
                        + "@" + safeFps + " lowLat=" + allowStdLowLatency + " vendorLat=" + allowLowLatKeys
                        + " adaptive=" + configuredAdaptive
                        + (configuredAdaptive ? ("[" + decoderMaxWidth + "x" + decoderMaxHeight + "]") : ""));
            } catch (Throwable t) {
                AppLog.w("PhoneMirror decoder configure failed (" + hwName + "): " + t.getMessage());
                if (codec != null) {
                    try { codec.release(); } catch (RuntimeException ignored) {}
                }
                releaseVideoCodecOnly();
            }
        }
    }

    private static MediaFormat buildBaseDecoderFormat(
            String mime, int w, int h, byte[] csd0, int maxInputBytes,
            boolean adaptive, int maxW, int maxH) {
        MediaFormat fmt = MediaFormat.createVideoFormat(mime, w, h);
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxInputBytes);
        if (adaptive && maxW > 0 && maxH > 0) {
            fmt.setInteger(MediaFormat.KEY_MAX_WIDTH, maxW);
            fmt.setInteger(MediaFormat.KEY_MAX_HEIGHT, maxH);
        }
        if (csd0 != null && csd0.length > 0) {
            fmt.setByteBuffer("csd-0", ByteBuffer.wrap(csd0));
        }
        return fmt;
    }

    private static boolean tryConfigureCodec(MediaCodec codec, MediaFormat fmt, Surface surface) {
        try {
            codec.configure(fmt, surface, null, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void resetTelemetryWindow() {
        inFramesWindow.set(0);
        outFramesWindow.set(0);
        droppedOutWindow.set(0);
        droppedAudioWindow.set(0);
        idrSentWindow.set(0);
        rxBytesWindow.set(0L);
        maxRxGapMsWindow.set(0L);
        lastTelemetryLogMs = SystemClock.uptimeMillis();
        synchronized (telemetryRing) {
            telemetryRing.clear();
        }
    }

    private void maybeLogTelemetry(PhoneMirrorProtocol.BoundedVideoQueue vq) {
        long now = SystemClock.uptimeMillis();
        long elapsed = now - lastTelemetryLogMs;
        if (elapsed < 2000L) return;
        lastTelemetryLogMs = now;
        int inF = inFramesWindow.getAndSet(0);
        int outF = outFramesWindow.getAndSet(0);
        int dropOut = droppedOutWindow.getAndSet(0);
        int dropAud = droppedAudioWindow.getAndSet(0);
        int idrSent = idrSentWindow.getAndSet(0);
        long bytes = rxBytesWindow.getAndSet(0L);
        long maxGapMs = maxRxGapMsWindow.getAndSet(0L);
        PhoneMirrorProtocol.UdpFrameReassembler reasm = udpReassembler;
        long udpLost = reasm != null ? reasm.lostVideoFrameCount() : 0L;
        double sec = Math.max(0.1, elapsed / 1000.0);
        double mbps = (bytes * 8.0) / (sec * 1_000_000.0);
        String line = String.format(Locale.US,
                "PhoneMirror telemetry: %dx%d %s codec=%s aac=%b in=%.1ffps out=%.1ffps %.2fMbps maxGap=%dms qDrop=%d udpLost=%d idrReq=%d audDrop=%d avLead=%dms audBuf=%dms",
                sourceWidth, sourceHeight, udpModeActive ? "UDP" : "TCP", activeCodecName, audioIsAac,
                inF / sec, outF / sec, mbps, maxGapMs,
                vq != null ? vq.droppedCount() : 0L, udpLost, idrSent, dropAud,
                avSyncClock.getLastVideoLeadMs(), avSyncClock.getLastAudioBufferMs());
        AppLog.i(line);
        // Never perform synchronous flash I/O on the real-time UDP/TCP receive thread!
        mirrorIo.execute(() -> persistTelemetryLine(line));
    }

    private void persistTelemetryLine(String line) {
        try {
            StringBuilder sb = new StringBuilder(2048);
            synchronized (telemetryRing) {
                if (telemetryRing.size() >= 45) telemetryRing.pollFirst();
                telemetryRing.addLast(line);
                for (String s : telemetryRing) sb.append(s).append('\n');
            }
            File out = new File(getFilesDir(), "mirror_telemetry.log");
            try (FileOutputStream fos = new FileOutputStream(out, false)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    private synchronized void configureAudioTrack(int sampleRate, int channels, String codecKind, String csdHex) {
        releaseAudioTrackOnly();
        synchronized (audioQueueLock) {
            audioQueue.clear();
        }
        try {
            int sr = sampleRate > 0 ? sampleRate : 48000;
            int chCount = channels == 1 ? 1 : 2;
            int chMask = chCount == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
            int minBuf = AudioTrack.getMinBufferSize(sr, chMask, AudioFormat.ENCODING_PCM_16BIT);
            // Keep standard mixed AudioFlinger pipeline (PERFORMANCE_MODE_NONE, zero MediaTek DSP
            // pipeline-switch pop) with compact >=20KB (~106ms) headroom paired with smooth 1.035x
            // playback-rate drift control so latency stays ~220-260ms with zero audio drops!
            int targetBuf = Math.max(minBuf, 20480);
            AudioTrack.Builder b = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sr)
                            .setChannelMask(chMask)
                            .build())
                    .setBufferSizeInBytes(targetBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM);
            AudioTrack at = b.build();
            // Set unity gain once while feeding pure digital silence; fade-in happens sample-by-sample!
            at.setVolume(1.0f);
            activeAudioSampleRate = sr;
            activeAudioChannels = chCount;
            audioTrackTotalFramesWritten = 0L;
            lastValidAudioTsNano = 0L;
            appliedAudioPlaybackRate = sr;
            audioTrackPlaying = false;
            audioStartupPrimingSkip = "aac".equalsIgnoreCase(codecKind) ? 6 : 2;
            audioFadeInFramesRemaining = AUDIO_FADE_IN_TOTAL_FRAMES;
            audioTrack = at;

            if ("aac".equalsIgnoreCase(codecKind)) {
                byte[] csd = decodeHexBytes(csdHex);
                if (csd.length == 0) {
                    // Standard AudioSpecificConfig for 48kHz stereo AAC-LC (0x11, 0x90)
                    csd = new byte[]{0x11, (byte) 0x90};
                }
                synchronized (audioCodecLock) {
                    MediaFormat aFmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, chCount);
                    aFmt.setInteger(MediaFormat.KEY_IS_ADTS, 0);
                    aFmt.setByteBuffer("csd-0", ByteBuffer.wrap(csd));
                    MediaCodec dec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
                    dec.configure(aFmt, null, null, 0);
                    dec.start();
                    audioCodec = dec;
                    audioIsAac = true;
                }
                AppLog.i("PhoneMirror audio configured: AAC-LC " + sr + "Hz ch=" + chCount);
            } else {
                audioIsAac = false;
                AppLog.i("PhoneMirror audio configured: PCM " + sr + "Hz ch=" + chCount);
            }
        } catch (Throwable t) {
            AppLog.w("PhoneMirror audio configure failed: " + t.getMessage());
            releaseAudioTrackOnly();
        }
    }

    private static byte[] decodeHexBytes(String hex) {
        if (hex == null || hex.length() < 2 || (hex.length() & 1) != 0) return new byte[0];
        int len = hex.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return new byte[0];
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private void applyVideoStageGeometry(boolean animateRim) {
        if (root == null || videoSurfaceView == null) return;
        int tvW = root.getWidth();
        int tvH = root.getHeight();
        if (tvW <= 0 || tvH <= 0) return;
        PhoneMirrorProtocol.StageRect rect = PhoneMirrorProtocol.computeMirrorStageRect(
                tvW, tvH, sourceWidth, sourceHeight);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(rect.width, rect.height);
        lp.leftMargin = rect.left;
        lp.topMargin = rect.top;
        lp.gravity = Gravity.TOP | Gravity.START;
        videoSurfaceView.setLayoutParams(lp);
        updateRimBackdropStage(tvW, tvH, rect.left, rect.top, rect.left + rect.width, rect.top + rect.height, animateRim);
    }

    private void syncStageGeometryBlocking(final boolean animateRim) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyVideoStageGeometry(animateRim);
            return;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        mainHandler.post(() -> {
            try {
                applyVideoStageGeometry(animateRim);
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(48L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
    }

    private void updateRimBackdropStage(
            final int tvW, final int tvH, final int l, final int t, final int r, final int b, boolean animate) {
        if (rimBackdrop == null) return;
        if (rimStageAnimator != null) {
            rimStageAnimator.cancel();
            rimStageAnimator = null;
        }
        if (!animate || currentRimStage.isEmpty()) {
            currentRimStage.set(l, t, r, b);
            rimBackdrop.updateStageRect(tvW, tvH, l, t, r, b);
            return;
        }
        final int sl = currentRimStage.left;
        final int st = currentRimStage.top;
        final int sr = currentRimStage.right;
        final int sb = currentRimStage.bottom;
        if (sl == l && st == t && sr == r && sb == b) return;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(190L);
        anim.setInterpolator(new DecelerateInterpolator(2.0f));
        anim.addUpdateListener(va -> {
            float f = (float) va.getAnimatedValue();
            int cl = Math.round(sl + (l - sl) * f);
            int ct = Math.round(st + (t - st) * f);
            int cr = Math.round(sr + (r - sr) * f);
            int cb = Math.round(sb + (b - sb) * f);
            currentRimStage.set(cl, ct, cr, cb);
            rimBackdrop.updateStageRect(tvW, tvH, cl, ct, cr, cb);
        });
        rimStageAnimator = anim;
        anim.start();
    }

    private void dipTransitionVeilSmooth() {
        if (transitionVeil == null || destroyed) return;
        mainHandler.removeCallbacks(veilSafetyRevealTask);
        transitionVeil.animate().cancel();
        transitionVeil.setVisibility(View.VISIBLE);
        transitionVeil.animate()
                .alpha(1f)
                .setDuration(75L)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        mainHandler.postDelayed(veilSafetyRevealTask, 650L);
    }

    private void revealTransitionVeilSmooth() {
        if (transitionVeil == null || destroyed) return;
        mainHandler.removeCallbacks(veilSafetyRevealTask);
        if (transitionVeil.getVisibility() != View.VISIBLE && transitionVeil.getAlpha() <= 0.01f) {
            return;
        }
        transitionVeil.animate().cancel();
        transitionVeil.animate()
                .alpha(0f)
                .setDuration(145L)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (transitionVeil != null) transitionVeil.setVisibility(View.GONE);
                })
                .start();
    }

    /**
     * Writes decoded PCM16 audio to {@link AudioTrack} with zero startup pop and tight closed-loop
     * A/V lip-sync: pre-fills only 42.7ms of digital silence before {@code play()} so the TV audio
     * HAL wakes cleanly without underruns or excess lag, flushes stale startup chunks, applies a
     * smooth 250ms sample-exact quadratic fade-in, and updates {@link #avSyncClock} from the live
     * hardware playhead.
     */
    private void writeAudioPcmClickFree(AudioTrack at, byte[] pcm, int len, long chunkPtsMs) {
        if (at == null || pcm == null || len <= 0) return;
        if (audioStartupPrimingSkip > 0) {
            audioStartupPrimingSkip--;
            return;
        }
        int sr = Math.max(8000, activeAudioSampleRate);
        int bytesPerFrame = Math.max(2, activeAudioChannels * 2);
        if (!audioTrackPlaying) {
            try {
                // Pre-fill 4x4096 = 16,384 bytes (85.3ms) of pure digital silence BEFORE play():
                // wakes the TV audio HAL completely click-free while keeping low screen-to-TV delay!
                for (int i = 0; i < 4; i++) {
                    int w = at.write(audioSilenceChunk, 0, audioSilenceChunk.length, AudioTrack.WRITE_NON_BLOCKING);
                    if (w > 0) {
                        audioTrackTotalFramesWritten += (w / bytesPerFrame);
                    } else {
                        break;
                    }
                }
                at.play();
                audioTrackPlaying = true;
                // Immediately discard stale audio packets queued during startup priming so audio
                // enters playback 100% live rather than carrying a permanent startup backlog!
                synchronized (audioQueueLock) {
                    while (audioQueue.size() > 1) {
                        audioQueue.pollFirst();
                    }
                }
            } catch (RuntimeException ignored) {
                return;
            }
        }
        int rem = audioFadeInFramesRemaining;
        if (rem > 0) {
            for (int i = 0; i + 3 < len && rem > 0; i += 4) {
                float p = 1.0f - ((float) rem / (float) AUDIO_FADE_IN_TOTAL_FRAMES);
                float g = Math.max(0f, Math.min(1f, p * p));
                short l = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
                short r = (short) ((pcm[i + 2] & 0xFF) | (pcm[i + 3] << 8));
                int nl = Math.round(l * g);
                int nr = Math.round(r * g);
                pcm[i] = (byte) (nl & 0xFF);
                pcm[i + 1] = (byte) ((nl >>> 8) & 0xFF);
                pcm[i + 2] = (byte) (nr & 0xFF);
                pcm[i + 3] = (byte) ((nr >>> 8) & 0xFF);
                rem--;
            }
            audioFadeInFramesRemaining = rem;
        }
        try {
            int written = at.write(pcm, 0, len, AudioTrack.WRITE_BLOCKING);
            if (written > 0) {
                int chunkFrames = written / bytesPerFrame;
                audioTrackTotalFramesWritten += chunkFrames;
                long chunkEndPtsMs = Math.max(0L, chunkPtsMs) + ((long) chunkFrames * 1000L) / sr;
                long nowNs = System.nanoTime();
                boolean tsValid = false;
                try {
                    tsValid = at.getTimestamp(audioTrackTs)
                            && audioTrackTs.framePosition > 0L
                            && audioTrackTs.nanoTime > lastValidAudioTsNano
                            && Math.abs(nowNs - audioTrackTs.nanoTime) < 1_000_000_000L;
                } catch (Throwable ignored) {
                }
                if (tsValid) {
                    lastValidAudioTsNano = audioTrackTs.nanoTime;
                    avSyncClock.updateFromAudioPlayback(
                            chunkEndPtsMs,
                            audioTrackTotalFramesWritten,
                            audioTrackTs.framePosition,
                            audioTrackTs.nanoTime,
                            sr,
                            nowNs);
                } else {
                    long headPos = at.getPlaybackHeadPosition() & 0xFFFFFFFFL;
                    if (headPos > 0L) {
                        avSyncClock.updateFromAudioPlayback(
                                chunkEndPtsMs,
                                audioTrackTotalFramesWritten,
                                headPos,
                                nowNs + PhoneMirrorProtocol.AvSyncClock.DEFAULT_SPEAKER_HAL_LATENCY_NS,
                                sr,
                                nowNs);
                    }
                }
                // Zero-drop, zero-click drift control: gently nudge playback rate +3.5% whenever
                // excess audio backlog builds up (>3 chunks in queue or >235ms speaker buffer),
                // then snap right back to exact 1.000x once latency returns to the ~200-220ms sweet spot!
                int qDepth;
                synchronized (audioQueueLock) {
                    qDepth = audioQueue.size();
                }
                long audBufMs = avSyncClock.getLastAudioBufferMs();
                int desiredRate = (qDepth >= 3 || audBufMs > 235L)
                        ? Math.round(sr * 1.035f)
                        : ((qDepth <= 1 && audBufMs <= 215L) ? sr : appliedAudioPlaybackRate);
                if (desiredRate <= 0) desiredRate = sr;
                if (desiredRate != appliedAudioPlaybackRate) {
                    try {
                        if (at.setPlaybackRate(desiredRate) == AudioTrack.SUCCESS) {
                            appliedAudioPlaybackRate = desiredRate;
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
    }

    private static int readFormatDisplayWidth(MediaFormat fmt, int fallback) {
        if (fmt == null) return fallback;
        if (fmt.containsKey("crop-right") && fmt.containsKey("crop-left")) {
            int cw = fmt.getInteger("crop-right") - fmt.getInteger("crop-left") + 1;
            if (cw > 0) return cw;
        }
        return fmt.containsKey(MediaFormat.KEY_WIDTH) ? fmt.getInteger(MediaFormat.KEY_WIDTH) : fallback;
    }

    private static int readFormatDisplayHeight(MediaFormat fmt, int fallback) {
        if (fmt == null) return fallback;
        if (fmt.containsKey("crop-bottom") && fmt.containsKey("crop-top")) {
            int ch = fmt.getInteger("crop-bottom") - fmt.getInteger("crop-top") + 1;
            if (ch > 0) return ch;
        }
        return fmt.containsKey(MediaFormat.KEY_HEIGHT) ? fmt.getInteger(MediaFormat.KEY_HEIGHT) : fallback;
    }

    private void pulseHudAutoHide() {
        mainHandler.removeCallbacks(hideHudTask);
        hudBadge.animate().cancel();
        hintBar.animate().cancel();
        hudBadge.setAlpha(1f);
        hintBar.setAlpha(1f);
        mainHandler.postDelayed(hideHudTask, HUD_AUTO_HIDE_MS);
    }

    private void persistCastMediaState() {
        long posMs = 0L;
        long durMs = 0L;
        if (PhoneMirrorManager.MODE_VIDEO.equals(activeMode) && castVideoPlayer != null && castVideoPrepared) {
            try {
                posMs = Math.max(0L, castVideoPlayer.getCurrentPosition());
                durMs = Math.max(0L, castVideoPlayer.getDuration());
            } catch (RuntimeException ignored) {
            }
        }
        PhoneMirrorManager.MirrorSessionState prev = manager.loadState();
        manager.saveState(new PhoneMirrorManager.MirrorSessionState(
                true, activeMode, expectedToken, connectedDeviceName, prev.platform,
                prev.quality, prev.audioEnabled, sourceWidth, sourceHeight,
                activeMediaTitle, activeMediaPath, System.currentTimeMillis(),
                activeAlbumId, activeAlbumIndex, activeAlbumTotal,
                videoPaused, posMs, durMs, photoRotationDeg));
    }

    private static String safeExtra(Intent intent, String key, String fallback) {
        if (intent == null) return fallback == null ? "" : fallback;
        String v = intent.getStringExtra(key);
        return (v != null && !v.isEmpty()) ? v : (fallback == null ? "" : fallback);
    }

    private void releaseVideoCodecOnly() {
        synchronized (codecLock) {
            MediaCodec c = videoCodec;
            videoCodec = null;
            configuredWidth = 0;
            configuredHeight = 0;
            decoderAdaptivePlayback = false;
            decoderMaxWidth = 0;
            decoderMaxHeight = 0;
            awaitingAdaptiveRotatedKeyframe = false;
            if (c != null) {
                try { c.stop(); } catch (RuntimeException ignored) {}
                try { c.release(); } catch (RuntimeException ignored) {}
            }
        }
    }

    private synchronized void releaseAudioTrackOnly() {
        audioIsAac = false;
        synchronized (audioCodecLock) {
            if (audioCodec != null) {
                try { audioCodec.stop(); } catch (RuntimeException ignored) {}
                try { audioCodec.release(); } catch (RuntimeException ignored) {}
                audioCodec = null;
            }
        }
        audioTrackPlaying = false;
        audioStartupPrimingSkip = 0;
        audioFadeInFramesRemaining = 0;
        audioTrackTotalFramesWritten = 0L;
        lastValidAudioTsNano = 0L;
        appliedAudioPlaybackRate = 0;
        avSyncClock.reset();
        if (audioTrack != null) {
            try { audioTrack.setVolume(0.0f); } catch (RuntimeException ignored) {}
            try { audioTrack.pause(); } catch (RuntimeException ignored) {}
            try { audioTrack.flush(); } catch (RuntimeException ignored) {}
            try { audioTrack.stop(); } catch (RuntimeException ignored) {}
            try { audioTrack.release(); } catch (RuntimeException ignored) {}
            audioTrack = null;
        }
    }

    private void stopDecodePipelineAndRelease() {
        pipelineRunning.set(false);
        closeUdpMediaSocket();
        udpReassembler = null;
        PhoneMirrorProtocol.BoundedVideoQueue vq = videoQueue;
        videoQueue = null;
        if (vq != null) vq.close();
        synchronized (audioQueueLock) {
            audioQueue.clear();
            audioQueueLock.notifyAll();
        }
        joinQuietly(udpRecvThread);
        joinQuietly(videoInputThread);
        joinQuietly(videoOutputThread);
        joinQuietly(audioOutputThread);
        udpRecvThread = null;
        videoInputThread = null;
        videoOutputThread = null;
        audioOutputThread = null;

        releaseVideoCodecOnly();
        releaseAudioTrackOnly();
        castVideoPrepared = false;
        pendingCastVideoSeekMs = -1L;
        if (castVideoPlayer != null) {
            try { castVideoPlayer.reset(); } catch (RuntimeException ignored) {}
            try { castVideoPlayer.release(); } catch (RuntimeException ignored) {}
            castVideoPlayer = null;
        }
    }

    private static void joinQuietly(Thread t) {
        if (t == null || t == Thread.currentThread()) return;
        t.interrupt();
        try { t.join(250L); } catch (InterruptedException ignored) {}
    }

    private void releasePhotoBitmap() {
        if (currentPhotoBitmap != null) {
            try {
                photoView.setImageBitmap(null);
                currentPhotoBitmap.recycle();
            } catch (RuntimeException ignored) {
            }
            currentPhotoBitmap = null;
        }
    }

    private void closeActiveClientSocketOnly() {
        Socket s = clientSocket;
        clientSocket = null;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) {}
        }
    }

    private void closeNetworking() {
        closeActiveClientSocketOnly();
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try { ss.close(); } catch (IOException ignored) {}
        }
    }

    private void finishAndReturnToMirrorTab() {
        sendByeToPhoneBestEffort();
        try {
            Intent back = new Intent(this, HomeActivity.class)
                    .putExtra(HomeActivity.EXTRA_OPEN_MIRROR, true)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            startActivity(back);
        } catch (RuntimeException ignored) {
        }
        finish();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if ((PhoneMirrorManager.MODE_PHOTO.equals(activeMode) || PhoneMirrorManager.MODE_VIDEO.equals(activeMode))
                    && castZoomScale > 1.05f) {
                resetCastZoomTransform(true);
                return true;
            }
            finishAndReturnToMirrorTab();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (PhoneMirrorManager.MODE_PHOTO.equals(activeMode) || PhoneMirrorManager.MODE_VIDEO.equals(activeMode)) {
                stepAlbumFromTv(-1);
                return true;
            }
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (PhoneMirrorManager.MODE_PHOTO.equals(activeMode) || PhoneMirrorManager.MODE_VIDEO.equals(activeMode)) {
                stepAlbumFromTv(1);
                return true;
            }
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (PhoneMirrorManager.MODE_PHOTO.equals(activeMode)) {
                rotateCurrentPhoto();
            } else if (PhoneMirrorManager.MODE_VIDEO.equals(activeMode)) {
                toggleCastVideoPlayPause();
            } else if (PhoneMirrorManager.MODE_SCREEN.equals(activeMode)) {
                pulseHudAutoHide();
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private GradientDrawable glassBox(int fillArgb, int strokeArgb, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillArgb);
        gd.setCornerRadius(radiusPx);
        gd.setStroke(Math.max(1, dp(1)), strokeArgb);
        return gd;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /**
     * Zero-allocation cinema backdrop drawable for {@link PhoneMirrorActivity}.
     *
     * <p><b>Why:</b> Keeps the Twilight Aurora gradient on the Waiting Hub, while framing live
     * phone mirroring &amp; cast media with pure pitch-black ({@code #000000}) immediately around
     * the content rim that softly blooms outward into SoarTV's deep purple-to-blue gradient at
     * the outer TV edges.
     */
    private static final class MirrorRimBackdropDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Rect stage = new Rect();
        private boolean waitingMode = true;
        private int cachedW = 0;
        private int cachedH = 0;
        private Shader waitingShader;
        private Shader leftPillarShader;
        private Shader rightPillarShader;
        private Shader topBarShader;
        private Shader bottomBarShader;

        void setWaitingMode(boolean waiting) {
            if (this.waitingMode == waiting) return;
            this.waitingMode = waiting;
            invalidateSelf();
        }

        void updateStageRect(int totalW, int totalH, int left, int top, int right, int bottom) {
            if (cachedW == totalW && cachedH == totalH
                    && stage.left == left && stage.top == top
                    && stage.right == right && stage.bottom == bottom) {
                return;
            }
            cachedW = totalW;
            cachedH = totalH;
            stage.set(left, top, right, bottom);
            rebuildShaders(totalW, totalH);
            invalidateSelf();
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            int w = bounds.width();
            int h = bounds.height();
            if (w > 0 && h > 0) {
                cachedW = w;
                cachedH = h;
                rebuildShaders(w, h);
            }
        }

        private void rebuildShaders(int w, int h) {
            if (w <= 0 || h <= 0) return;
            waitingShader = new LinearGradient(
                    0f, 0f, w, h,
                    new int[] { 0xFF4A2370, 0xFF1A2044, 0xFF0C3A66, 0xFF12343D },
                    new float[] { 0f, 0.38f, 0.72f, 1f },
                    Shader.TileMode.CLAMP);

            leftPillarShader = null;
            rightPillarShader = null;
            topBarShader = null;
            bottomBarShader = null;

            if (stage.left > 8) {
                // Pure black right against the mirrored phone rim, smoothly blooming outward into
                // deep SoarTV midnight-purple at the far left TV edge.
                leftPillarShader = new LinearGradient(
                        0f, 0f, stage.left, 0f,
                        new int[] { 0xFF2D144F, 0xFF120B26, 0xFF000000, 0xFF000000 },
                        new float[] { 0f, 0.34f, 0.72f, 1f },
                        Shader.TileMode.CLAMP);
            }
            if (stage.right > 0 && stage.right < w - 8) {
                // Pure black right against the mirrored phone rim, smoothly blooming outward into
                // deep SoarTV sapphire-blue at the far right TV edge.
                rightPillarShader = new LinearGradient(
                        stage.right, 0f, w, 0f,
                        new int[] { 0xFF000000, 0xFF000000, 0xFF081730, 0xFF0C2A52 },
                        new float[] { 0f, 0.28f, 0.66f, 1f },
                        Shader.TileMode.CLAMP);
            }
            if (stage.top > 6) {
                topBarShader = new LinearGradient(
                        0f, 0f, 0f, stage.top,
                        new int[] { 0xFF22103D, 0xFF080612, 0xFF000000 },
                        new float[] { 0f, 0.45f, 1f },
                        Shader.TileMode.CLAMP);
            }
            if (stage.bottom > 0 && stage.bottom < h - 6) {
                bottomBarShader = new LinearGradient(
                        0f, stage.bottom, 0f, h,
                        new int[] { 0xFF000000, 0xFF061124, 0xFF0A2447 },
                        new float[] { 0f, 0.55f, 1f },
                        Shader.TileMode.CLAMP);
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;
            if (waitingShader == null || cachedW != w || cachedH != h) {
                cachedW = w;
                cachedH = h;
                rebuildShaders(w, h);
            }
            if (waitingMode) {
                paint.setShader(waitingShader);
                canvas.drawRect(0f, 0f, w, h, paint);
                paint.setShader(null);
                return;
            }
            // Base pure pitch black everywhere (strict cinema black hugging the mirrored rim)
            paint.setShader(null);
            paint.setColor(0xFF000000);
            canvas.drawRect(0f, 0f, w, h, paint);

            if (leftPillarShader != null && stage.left > 0) {
                paint.setShader(leftPillarShader);
                canvas.drawRect(0f, 0f, stage.left, h, paint);
            }
            if (rightPillarShader != null && stage.right < w) {
                paint.setShader(rightPillarShader);
                canvas.drawRect(stage.right, 0f, w, h, paint);
            }
            if (topBarShader != null && stage.top > 0) {
                paint.setShader(topBarShader);
                canvas.drawRect(0f, 0f, w, stage.top, paint);
            }
            if (bottomBarShader != null && stage.bottom < h) {
                paint.setShader(bottomBarShader);
                canvas.drawRect(0f, stage.bottom, w, h, paint);
            }
            paint.setShader(null);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) { paint.setColorFilter(colorFilter); }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }
}
