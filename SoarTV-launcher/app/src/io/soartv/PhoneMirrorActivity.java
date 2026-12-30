package io.soartv;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
    public static final String EXTRA_DEVICE_NAME = "io.soartv.MIRROR_DEVICE_NAME";
    public static final String EXTRA_LAN_URL = "io.soartv.MIRROR_LAN_URL";

    public static final String ACTION_MIRROR_CMD = "io.soartv.PHONE_MIRROR_CMD";
    public static final String EXTRA_CMD = "cmd";

    private static final long HUD_AUTO_HIDE_MS = 3_600L;
    private static final int SOCKET_RECV_BUF_BYTES = 256 * 1024;
    private static final int UDP_RECV_BUF_BYTES = 1024 * 1024;
    private static final int MAX_PENDING_VIDEO_FRAMES = 60;
    private static final int MAX_PENDING_AUDIO_CHUNKS = 24;
    private static final long MIN_IDR_FEEDBACK_INTERVAL_MS = 250L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mirrorIo = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "soartv-mirror-io");
        t.setDaemon(true);
        return t;
    });

    private final Object codecLock = new Object();
    private final Object audioQueueLock = new Object();
    private final Object controlOutLock = new Object();
    private final ArrayDeque<byte[]> audioQueue = new ArrayDeque<>();
    private final PhoneMirrorProtocol.PtsPacer ptsPacer = new PhoneMirrorProtocol.PtsPacer();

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
    private boolean videoPaused = false;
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
    private volatile Surface videoSurface;
    private volatile MediaCodec videoCodec;
    private volatile String activeVideoMime = MediaFormat.MIMETYPE_VIDEO_AVC;
    private volatile String activeCodecName = "";
    private volatile AudioTrack audioTrack;
    private volatile MediaCodec audioCodec;
    private volatile boolean audioIsAac = false;
    private final Object audioCodecLock = new Object();
    private MediaPlayer castVideoPlayer;
    private Bitmap currentPhotoBitmap;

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
            } else if ("show_media".equals(cmd)) {
                String mode = intent.getStringExtra(EXTRA_MODE);
                String path = intent.getStringExtra(EXTRA_MEDIA_PATH);
                String title = intent.getStringExtra(EXTRA_MEDIA_TITLE);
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
        GradientDrawable aurora = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[] { 0xFF4A2370, 0xFF1A2044, 0xFF0C3A66, 0xFF12343D });
        root.setBackground(aurora);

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
                        try { castVideoPlayer.setSurface(s); } catch (RuntimeException ignored) {}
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
                applyVideoStageGeometry();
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
            showCastMedia(mode, intent.getStringExtra(EXTRA_MEDIA_PATH), intent.getStringExtra(EXTRA_MEDIA_TITLE));
            ensureTcpServerListening();
            return;
        }

        showWaitingHub();
        ensureTcpServerListening();
    }

    private void showWaitingHub() {
        activeMode = PhoneMirrorManager.MODE_WAITING;
        stopDecodePipelineAndRelease();
        releasePhotoBitmap();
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
        closeActiveClientSocketOnly();
        stopDecodePipelineAndRelease();
        releasePhotoBitmap();

        String safeTitle = (title == null || title.trim().isEmpty()) ? file.getName() : title.trim();
        waitingCard.setVisibility(View.GONE);
        hudBadge.setVisibility(View.VISIBLE);
        hudTitle.setText(safeTitle);

        if (PhoneMirrorManager.MODE_PHOTO.equals(mode)) {
            activeMode = PhoneMirrorManager.MODE_PHOTO;
            videoSurfaceView.setVisibility(View.GONE);
            photoView.setVisibility(View.VISIBLE);
            photoRotationDeg = 0;
            hudMeta.setText(Ui.tr("Cast Photo · OK to Rotate · Back to Close"));
            hintBar.setText(Ui.tr("OK: Rotate   |   Back: Close"));
            loadPhotoAsync(file);
            saveStateQuietly(PhoneMirrorManager.MODE_PHOTO, safeTitle, filePath);
            pulseHudAutoHide();
        } else {
            activeMode = PhoneMirrorManager.MODE_VIDEO;
            photoView.setVisibility(View.GONE);
            videoSurfaceView.setVisibility(View.VISIBLE);
            videoPaused = false;
            hudMeta.setText(Ui.tr("Cast Video · OK to Play/Pause · Back to Close"));
            hintBar.setText(Ui.tr("OK: Play / Pause   |   Back: Close"));
            startCastVideoFile(file);
            saveStateQuietly(PhoneMirrorManager.MODE_VIDEO, safeTitle, filePath);
            pulseHudAutoHide();
        }
    }

    private void loadPhotoAsync(final File file) {
        mirrorIo.execute(() -> {
            Bitmap bmp = decodeOrientedPhoto(file, 3840, 2160);
            mainHandler.post(() -> {
                if (destroyed) {
                    if (bmp != null) bmp.recycle();
                    return;
                }
                releasePhotoBitmap();
                if (bmp == null) {
                    Toast.makeText(this, Ui.tr("Could not display photo"), Toast.LENGTH_SHORT).show();
                    showWaitingHub();
                    return;
                }
                currentPhotoBitmap = bmp;
                photoView.setImageBitmap(bmp);
                photoView.setRotation(0f);
            });
        });
    }

    private static Bitmap decodeOrientedPhoto(File file, int maxW, int maxH) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            int sample = 1;
            while ((bounds.outWidth / sample) > maxW * 2 || (bounds.outHeight / sample) > maxH * 2) {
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
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void rotateCurrentPhoto() {
        if (!PhoneMirrorManager.MODE_PHOTO.equals(activeMode)) return;
        photoRotationDeg = (photoRotationDeg + 90) % 360;
        photoView.animate().rotation(photoRotationDeg).setDuration(180).start();
        pulseHudAutoHide();
    }

    private void startCastVideoFile(File file) {
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build());
            mp.setLooping(true);
            if (videoSurface != null) mp.setSurface(videoSurface);
            mp.setOnVideoSizeChangedListener((player, width, height) -> {
                if (width > 0 && height > 0) {
                    sourceWidth = width;
                    sourceHeight = height;
                    applyVideoStageGeometry();
                }
            });
            mp.setOnPreparedListener(player -> {
                if (destroyed) return;
                if (videoSurface != null) player.setSurface(videoSurface);
                player.start();
            });
            mp.setOnErrorListener((player, what, extra) -> {
                Toast.makeText(this, Ui.tr("Could not play cast video"), Toast.LENGTH_SHORT).show();
                showWaitingHub();
                return true;
            });
            mp.setDataSource(file.getAbsolutePath());
            mp.prepareAsync();
            castVideoPlayer = mp;
        } catch (IOException | RuntimeException e) {
            Toast.makeText(this, Ui.tr("Could not play cast video"), Toast.LENGTH_SHORT).show();
            showWaitingHub();
        }
    }

    private void toggleCastVideoPlayPause() {
        if (!PhoneMirrorManager.MODE_VIDEO.equals(activeMode) || castVideoPlayer == null) return;
        try {
            if (videoPaused) {
                castVideoPlayer.start();
                videoPaused = false;
                hudMeta.setText(Ui.tr("Playing · OK to Pause · Back to Close"));
            } else {
                castVideoPlayer.pause();
                videoPaused = true;
                hudMeta.setText(Ui.tr("Paused · OK to Resume · Back to Close"));
            }
            pulseHudAutoHide();
        } catch (RuntimeException ignored) {
        }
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
                    try { sock.setTrafficClass(0xB8); } catch (IOException ignored) {}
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

            mainHandler.post(() -> enterLiveScreenMirrorMode(devName, initW, initH, hasAudio));
            waitForSurfaceReady(2500L);
            if (videoSurface == null || destroyed) {
                AppLog.w("PhoneMirrorActivity surface did not become ready");
                return;
            }

            PhoneMirrorProtocol.BoundedVideoQueue vq = new PhoneMirrorProtocol.BoundedVideoQueue(MAX_PENDING_VIDEO_FRAMES);
            videoQueue = vq;
            ptsPacer.reset();
            resetTelemetryWindow();
            configureVideoDecoder(initW, initH, initFps, null);
            startDecodePipelineThreads(vq, udpModeActive ? sessionId : 0);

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
                if (f == null || f.type == PhoneMirrorProtocol.TYPE_BYE) break;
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
                            sourceWidth = nw > 0 ? nw : sourceWidth;
                            sourceHeight = nh > 0 ? nh : sourceHeight;
                            activeVideoMime = nextMime;
                            vq.clear();
                            ptsPacer.reset();
                            PhoneMirrorProtocol.UdpFrameReassembler reasm = udpReassembler;
                            if (reasm != null) reasm.reset();
                            mainHandler.post(this::applyVideoStageGeometry);
                            configureVideoDecoder(sourceWidth, sourceHeight, streamFps, null);
                        }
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
                            enqueueAudioChunk(f.payload);
                        }
                        break;
                    }
                    case PhoneMirrorProtocol.TYPE_KEEPALIVE:
                    default:
                        break;
                }
                maybeLogTelemetry(vq);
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
            if (!destroyed && PhoneMirrorManager.MODE_SCREEN.equals(activeMode)) {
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
            try { ds.setTrafficClass(0xB8); } catch (IOException ignored) {}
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

        // Thread 1B: Dedicated UDP media receiver (zero TCP Head-of-Line blocking & cwnd collapse!)
        if (udpSessionId != 0 && udpSocket != null) {
            final PhoneMirrorProtocol.UdpFrameReassembler reasm =
                    new PhoneMirrorProtocol.UdpFrameReassembler(udpSessionId);
            udpReassembler = reasm;
            udpRecvThread = new Thread(() -> {
                try { Process.setThreadPriority(Process.THREAD_PRIORITY_VIDEO); } catch (Throwable ignored) {}
                byte[] buf = new byte[2048];
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                while (pipelineRunning.get() && !destroyed) {
                    DatagramSocket ds = udpSocket;
                    if (ds == null || ds.isClosed()) break;
                    try {
                        pkt.setLength(buf.length);
                        ds.receive(pkt);
                        int len = pkt.getLength();
                        if (len <= 0) continue;
                        lastMediaRxMs = SystemClock.uptimeMillis();
                        rxBytesWindow.addAndGet(len);
                        PhoneMirrorProtocol.UdpIngestResult res = reasm.ingest(buf, len);
                        if (res.requestIdr) {
                            sendRequestIdrThrottled();
                        }
                        if (res.frame != null) {
                            if (res.frame.type == PhoneMirrorProtocol.TYPE_VIDEO_DATA) {
                                vq.offer(res.frame);
                            } else if (res.frame.type == PhoneMirrorProtocol.TYPE_AUDIO_DATA
                                    && res.frame.payload.length > 0) {
                                enqueueAudioChunk(res.frame.payload);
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
            byte[] lastCsd = null;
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
                    lastCsd = f.payload;
                    MediaCodec codec = videoCodec;
                    if (codec == null || configuredWidth != sourceWidth || configuredHeight != sourceHeight) {
                        configureVideoDecoder(sourceWidth, sourceHeight, streamFps, lastCsd);
                        vinAwaitingKeyframe = true;
                    } else {
                        queueInputFrame(codec, f.payload, f.timestampMs, MediaCodec.BUFFER_FLAG_CODEC_CONFIG);
                    }
                } else if (f.type == PhoneMirrorProtocol.TYPE_VIDEO_DATA) {
                    boolean isKey = f.isKeyframe();
                    if (vinAwaitingKeyframe && !isKey) {
                        continue;
                    }
                    MediaCodec codec = videoCodec;
                    if (codec == null && videoSurface != null) {
                        configureVideoDecoder(sourceWidth, sourceHeight, streamFps, lastCsd);
                        codec = videoCodec;
                    }
                    if (codec != null) {
                        int flags = isKey ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                        if (queueInputFrame(codec, f.payload, f.timestampMs, flags)) {
                            if (isKey) vinAwaitingKeyframe = false;
                            inFramesWindow.incrementAndGet();
                        } else {
                            vinAwaitingKeyframe = true;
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
            while (pipelineRunning.get() && !destroyed) {
                MediaCodec codec = videoCodec;
                if (codec == null) {
                    try { Thread.sleep(10L); } catch (InterruptedException e) { break; }
                    continue;
                }
                try {
                    int outIdx = codec.dequeueOutputBuffer(info, 12_000L);
                    if (outIdx >= 0) {
                        long renderNs = ptsPacer.computeRenderTimestampNs(info.presentationTimeUs, System.nanoTime());
                        codec.releaseOutputBuffer(outIdx, renderNs);
                        outFramesWindow.incrementAndGet();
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
                byte[] chunk;
                synchronized (audioQueueLock) {
                    while (pipelineRunning.get() && !destroyed && audioQueue.isEmpty()) {
                        try {
                            audioQueueLock.wait(50L);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    chunk = audioQueue.pollFirst();
                }
                if (chunk == null) continue;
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
                                if (inBuf != null && chunk.length <= inBuf.remaining()) {
                                    inBuf.clear();
                                    inBuf.put(chunk);
                                    ac.queueInputBuffer(inIdx, 0, chunk.length, 0L, 0);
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
                                            at.write(pcmScratch, 0, aInfo.size, AudioTrack.WRITE_BLOCKING);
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
                        at.write(chunk, 0, chunk.length, AudioTrack.WRITE_BLOCKING);
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        }, "soartv-mirror-aout");
        audioOutputThread.setDaemon(true);
        audioOutputThread.start();
    }

    private void enqueueAudioChunk(byte[] pcm) {
        synchronized (audioQueueLock) {
            while (audioQueue.size() >= MAX_PENDING_AUDIO_CHUNKS) {
                audioQueue.pollFirst();
                droppedAudioWindow.incrementAndGet();
            }
            audioQueue.addLast(pcm);
            audioQueueLock.notifyAll();
        }
    }

    private boolean queueInputFrame(MediaCodec codec, byte[] data, int timestampMs, int flags) {
        if (codec == null || data == null || data.length == 0) return false;
        try {
            int inIdx = -1;
            for (int attempt = 0; attempt < 4 && pipelineRunning.get() && !destroyed; attempt++) {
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
        releasePhotoBitmap();
        if (castVideoPlayer != null) {
            try { castVideoPlayer.stop(); castVideoPlayer.release(); } catch (RuntimeException ignored) {}
            castVideoPlayer = null;
        }
        waitingCard.setVisibility(View.GONE);
        photoView.setVisibility(View.GONE);
        videoSurfaceView.setVisibility(View.VISIBLE);
        applyVideoStageGeometry();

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

                // Attempt 1: Full low-latency + vendor tuning + operating rate.
                // Note: Portrait 992x2160 has ~2.14M pixels (same as 1080p, NOT 4K 8.3M pixels!),
                // so standard API 30 KEY_LOW_LATENCY is safe and eliminates MediaTek reorder buffering.
                boolean allowStdLowLatency = allowLowLatKeys || ((long) safeW * (long) safeH <= 2_600_000L);
                MediaFormat f1 = buildBaseDecoderFormat(mime, safeW, safeH, csd0, maxInBytes);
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
                if (!tryConfigureCodec(codec, f1, surf)) {
                    // Attempt 2: Priority + operating rate only (no vendor/low-latency keys)
                    MediaFormat f2 = buildBaseDecoderFormat(mime, safeW, safeH, csd0, maxInBytes);
                    f2.setInteger(MediaFormat.KEY_PRIORITY, 0);
                    f2.setInteger(MediaFormat.KEY_OPERATING_RATE, safeFps);
                    if (!tryConfigureCodec(codec, f2, surf)) {
                        // Attempt 3: Pure base video format
                        codec.configure(buildBaseDecoderFormat(mime, safeW, safeH, csd0, maxInBytes), surf, null, 0);
                    }
                }
                codec.start();
                videoCodec = codec;
                configuredWidth = safeW;
                configuredHeight = safeH;
                activeCodecName = resolvedName;
                AppLog.i("PhoneMirror decoder configured: " + resolvedName + " (" + mime + ") " + safeW + "x" + safeH
                        + "@" + safeFps + " lowLat=" + allowStdLowLatency + " vendorLat=" + allowLowLatKeys);
            } catch (Throwable t) {
                AppLog.w("PhoneMirror decoder configure failed (" + hwName + "): " + t.getMessage());
                if (codec != null) {
                    try { codec.release(); } catch (RuntimeException ignored) {}
                }
                releaseVideoCodecOnly();
            }
        }
    }

    private static MediaFormat buildBaseDecoderFormat(String mime, int w, int h, byte[] csd0, int maxInputBytes) {
        MediaFormat fmt = MediaFormat.createVideoFormat(mime, w, h);
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxInputBytes);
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
        PhoneMirrorProtocol.UdpFrameReassembler reasm = udpReassembler;
        long udpLost = reasm != null ? reasm.lostVideoFrameCount() : 0L;
        double sec = Math.max(0.1, elapsed / 1000.0);
        double mbps = (bytes * 8.0) / (sec * 1_000_000.0);
        String line = String.format(Locale.US,
                "PhoneMirror telemetry: %dx%d %s codec=%s aac=%b in=%.1ffps out=%.1ffps %.2fMbps qDrop=%d udpLost=%d idrReq=%d audDrop=%d",
                sourceWidth, sourceHeight, udpModeActive ? "UDP" : "TCP", activeCodecName, audioIsAac,
                inF / sec, outF / sec, mbps,
                vq != null ? vq.droppedCount() : 0L, udpLost, idrSent, dropAud);
        AppLog.i(line);
        persistTelemetryLine(line);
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
        try {
            int sr = sampleRate > 0 ? sampleRate : 48000;
            int chCount = channels == 1 ? 1 : 2;
            int chMask = chCount == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
            int minBuf = AudioTrack.getMinBufferSize(sr, chMask, AudioFormat.ENCODING_PCM_16BIT);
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
                    .setBufferSizeInBytes(Math.max(minBuf * 2, 16384))
                    .setTransferMode(AudioTrack.MODE_STREAM);
            if (Build.VERSION.SDK_INT >= 26) {
                b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
            }
            AudioTrack at = b.build();
            at.play();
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

    private void applyVideoStageGeometry() {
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
    }

    private void pulseHudAutoHide() {
        mainHandler.removeCallbacks(hideHudTask);
        hudBadge.animate().cancel();
        hintBar.animate().cancel();
        hudBadge.setAlpha(1f);
        hintBar.setAlpha(1f);
        mainHandler.postDelayed(hideHudTask, HUD_AUTO_HIDE_MS);
    }

    private void saveStateQuietly(String mode, String title, String path) {
        PhoneMirrorManager.MirrorSessionState prev = manager.loadState();
        manager.saveState(new PhoneMirrorManager.MirrorSessionState(
                true, mode, expectedToken, connectedDeviceName, prev.platform,
                prev.quality, prev.audioEnabled, sourceWidth, sourceHeight, title, path, System.currentTimeMillis()));
    }

    private void releaseVideoCodecOnly() {
        synchronized (codecLock) {
            MediaCodec c = videoCodec;
            videoCodec = null;
            configuredWidth = 0;
            configuredHeight = 0;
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
        if (audioTrack != null) {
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
        if (castVideoPlayer != null) {
            try { castVideoPlayer.stop(); castVideoPlayer.release(); } catch (RuntimeException ignored) {}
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
            finishAndReturnToMirrorTab();
            return true;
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
}
