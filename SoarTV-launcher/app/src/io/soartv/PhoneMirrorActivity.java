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
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.ExifInterface;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.TextureView;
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
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen native Phone Mirroring &amp; Media Casting receiver running in isolated
 * {@code android:process=":mirror"} with Zero PC Dependency.
 *
 * <p><b>Why:</b> Keeps hardware H.264 decoding, PCM audio playback, TCP streaming, and 4K photo
 * bitmaps cleanly isolated from the 60fps {@code :home} Canvas process while delivering instant
 * portrait (9:16) &amp; landscape (16:9) phone mirroring for Android and instant Camera Roll photo
 * &amp; video casting for iPhone &amp; Android.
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

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mirrorIo = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "soartv-mirror-io");
        t.setDaemon(true);
        return t;
    });

    private PhoneMirrorManager manager;
    private String activeMode = PhoneMirrorManager.MODE_WAITING;
    private String expectedToken = "";
    private String lanUrl = "";
    private String connectedDeviceName = "";
    private int sourceWidth = 0;
    private int sourceHeight = 0;
    private int photoRotationDeg = 0;
    private boolean videoPaused = false;
    private volatile boolean destroyed = false;

    // TCP receiver & hardware decode state
    private volatile ServerSocket serverSocket;
    private volatile Socket clientSocket;
    private Surface videoSurface;
    private MediaCodec videoCodec;
    private AudioTrack audioTrack;
    private MediaPlayer castVideoPlayer;
    private Bitmap currentPhotoBitmap;

    // Views
    private FrameLayout root;
    private TextureView videoTexture;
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
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Ui.init(this);
        manager = PhoneMirrorManager.get(this);

        buildUi();
        registerCmdReceiver();
        handleIntent(getIntent());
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
        releaseVideoAndAudio();
        releasePhotoBitmap();
        manager.clearSession();
        mirrorIo.shutdownNow();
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

        // 1. Hardware Video TextureView (live H.264 mirror OR uploaded camera video)
        videoTexture = new TextureView(this);
        videoTexture.setVisibility(View.GONE);
        videoTexture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                videoSurface = new Surface(surface);
                if (castVideoPlayer != null) {
                    try { castVideoPlayer.setSurface(videoSurface); } catch (RuntimeException ignored) {}
                }
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int w, int h) {}
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                releaseVideoCodecOnly();
                if (videoSurface != null) {
                    videoSurface.release();
                    videoSurface = null;
                }
                return true;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
        });
        root.addView(videoTexture, new FrameLayout.LayoutParams(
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
        releaseVideoAndAudio();
        releasePhotoBitmap();
        videoTexture.setVisibility(View.GONE);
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
        releaseVideoAndAudio();
        releasePhotoBitmap();

        String safeTitle = (title == null || title.trim().isEmpty()) ? file.getName() : title.trim();
        waitingCard.setVisibility(View.GONE);
        hudBadge.setVisibility(View.VISIBLE);
        hudTitle.setText(safeTitle);

        if (PhoneMirrorManager.MODE_PHOTO.equals(mode)) {
            activeMode = PhoneMirrorManager.MODE_PHOTO;
            videoTexture.setVisibility(View.GONE);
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
            videoTexture.setVisibility(View.VISIBLE);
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

    // MARK: - Low-Latency LAN TCP Screen + Audio Mirror Receiver (Port 8486)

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
                    sock.setSoTimeout(15_000);
                    handleMirrorClientConnection(sock);
                }
            } catch (IOException ignored) {
            }
        });
    }

    private void handleMirrorClientConnection(Socket sock) {
        closeActiveClientSocketOnly();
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
            final int initW = Math.max(360, CloudVaultCrypto.JsonCodec.optInt(meta, "width", 1080));
            final int initH = Math.max(360, CloudVaultCrypto.JsonCodec.optInt(meta, "height", 1920));
            final boolean hasAudio = CloudVaultCrypto.JsonCodec.optBoolean(meta, "audioEnabled", true);

            PhoneMirrorProtocol.writeJsonFrame(rawOut, PhoneMirrorProtocol.TYPE_ACK,
                    "{\"ok\":true,\"port\":" + PhoneMirrorProtocol.MIRROR_TCP_PORT + "}", 0);

            connectedDeviceName = devName;
            sourceWidth = initW;
            sourceHeight = initH;

            mainHandler.post(() -> enterLiveScreenMirrorMode(devName, initW, initH, hasAudio));
            waitForSurfaceReady(2500L);
            configureVideoDecoder(initW, initH, null);

            byte[] pendingCsd = null;
            while (!destroyed && !sock.isClosed()) {
                PhoneMirrorProtocol.Frame f = PhoneMirrorProtocol.readFrame(rawIn);
                if (f == null || f.type == PhoneMirrorProtocol.TYPE_BYE) break;

                switch (f.type) {
                    case PhoneMirrorProtocol.TYPE_VIDEO_CONFIG: {
                        pendingCsd = f.payload;
                        configureVideoDecoder(sourceWidth, sourceHeight, pendingCsd);
                        break;
                    }
                    case PhoneMirrorProtocol.TYPE_VIDEO_DATA: {
                        if (videoCodec == null && videoSurface != null) {
                            configureVideoDecoder(sourceWidth, sourceHeight, pendingCsd);
                        }
                        feedVideoNal(f.payload, f.timestampMs, f.isKeyframe());
                        break;
                    }
                    case PhoneMirrorProtocol.TYPE_ROTATION: {
                        Map<String, Object> rot = CloudVaultCrypto.JsonCodec.parseJsonObject(f.payloadUtf8());
                        int nw = CloudVaultCrypto.JsonCodec.optInt(rot, "width", sourceWidth);
                        int nh = CloudVaultCrypto.JsonCodec.optInt(rot, "height", sourceHeight);
                        if (nw > 0 && nh > 0 && (nw != sourceWidth || nh != sourceHeight)) {
                            sourceWidth = nw;
                            sourceHeight = nh;
                            mainHandler.post(this::applyVideoStageGeometry);
                            configureVideoDecoder(sourceWidth, sourceHeight, pendingCsd);
                        }
                        break;
                    }
                    case PhoneMirrorProtocol.TYPE_AUDIO_CONFIG: {
                        Map<String, Object> ac = CloudVaultCrypto.JsonCodec.parseJsonObject(f.payloadUtf8());
                        int sr = CloudVaultCrypto.JsonCodec.optInt(ac, "sampleRate", 48000);
                        int ch = CloudVaultCrypto.JsonCodec.optInt(ac, "channels", 2);
                        configureAudioTrack(sr, ch);
                        break;
                    }
                    case PhoneMirrorProtocol.TYPE_AUDIO_DATA: {
                        AudioTrack at = audioTrack;
                        if (at != null && f.payload.length > 0) {
                            try {
                                at.write(f.payload, 0, f.payload.length, AudioTrack.WRITE_NON_BLOCKING);
                            } catch (RuntimeException ignored) {
                            }
                        }
                        break;
                    }
                    case PhoneMirrorProtocol.TYPE_KEEPALIVE:
                    default:
                        break;
                }
            }
        } catch (IOException | RuntimeException ignored) {
        } finally {
            releaseVideoAndAudio();
            if (!destroyed && PhoneMirrorManager.MODE_SCREEN.equals(activeMode)) {
                mainHandler.post(() -> {
                    Toast.makeText(this, Ui.tr("Phone mirroring ended"), Toast.LENGTH_SHORT).show();
                    showWaitingHub();
                });
            }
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
        videoTexture.setVisibility(View.VISIBLE);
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
            try { Thread.sleep(25L); } catch (InterruptedException e) { break; }
        }
    }

    private synchronized void configureVideoDecoder(int width, int height, byte[] csd0) {
        if (videoSurface == null || destroyed) return;
        releaseVideoCodecOnly();
        try {
            MediaCodec codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            MediaFormat fmt = MediaFormat.createVideoFormat(
                    MediaFormat.MIMETYPE_VIDEO_AVC, Math.max(360, width), Math.max(360, height));
            if (Build.VERSION.SDK_INT >= 30 && Math.max(width, height) <= 2560) {
                fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            }
            if (csd0 != null && csd0.length > 0) {
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(csd0));
            }
            codec.configure(fmt, videoSurface, null, 0);
            codec.start();
            videoCodec = codec;
        } catch (IOException | RuntimeException ignored) {
            releaseVideoCodecOnly();
        }
    }

    private synchronized void feedVideoNal(byte[] nal, int timestampMs, boolean keyframe) {
        MediaCodec codec = videoCodec;
        if (codec == null || nal == null || nal.length == 0) return;
        try {
            int inIdx = codec.dequeueInputBuffer(8_000L);
            if (inIdx >= 0) {
                ByteBuffer buf = codec.getInputBuffer(inIdx);
                if (buf != null) {
                    buf.clear();
                    buf.put(nal);
                    int flags = keyframe ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    codec.queueInputBuffer(inIdx, 0, nal.length, Math.max(0L, timestampMs) * 1000L, flags);
                }
            }
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int outIdx = codec.dequeueOutputBuffer(info, 0L);
            while (outIdx >= 0) {
                codec.releaseOutputBuffer(outIdx, true);
                outIdx = codec.dequeueOutputBuffer(info, 0L);
            }
        } catch (RuntimeException ignored) {
        }
    }

    private synchronized void configureAudioTrack(int sampleRate, int channels) {
        releaseAudioTrackOnly();
        try {
            int sr = sampleRate > 0 ? sampleRate : 48000;
            int chMask = channels == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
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
                    .setBufferSizeInBytes(Math.max(minBuf * 2, 8192))
                    .setTransferMode(AudioTrack.MODE_STREAM);
            if (Build.VERSION.SDK_INT >= 26) {
                b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
            }
            AudioTrack at = b.build();
            at.play();
            audioTrack = at;
        } catch (RuntimeException ignored) {
            releaseAudioTrackOnly();
        }
    }

    private void applyVideoStageGeometry() {
        if (root == null || videoTexture == null) return;
        int tvW = root.getWidth();
        int tvH = root.getHeight();
        if (tvW <= 0 || tvH <= 0) return;
        PhoneMirrorProtocol.StageRect rect = PhoneMirrorProtocol.computeMirrorStageRect(
                tvW, tvH, sourceWidth, sourceHeight);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(rect.width, rect.height);
        lp.leftMargin = rect.left;
        lp.topMargin = rect.top;
        lp.gravity = Gravity.TOP | Gravity.START;
        videoTexture.setLayoutParams(lp);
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

    private synchronized void releaseVideoCodecOnly() {
        if (videoCodec != null) {
            try { videoCodec.stop(); } catch (RuntimeException ignored) {}
            try { videoCodec.release(); } catch (RuntimeException ignored) {}
            videoCodec = null;
        }
    }

    private synchronized void releaseAudioTrackOnly() {
        if (audioTrack != null) {
            try { audioTrack.stop(); } catch (RuntimeException ignored) {}
            try { audioTrack.release(); } catch (RuntimeException ignored) {}
            audioTrack = null;
        }
    }

    private void releaseVideoAndAudio() {
        releaseVideoCodecOnly();
        releaseAudioTrackOnly();
        if (castVideoPlayer != null) {
            try { castVideoPlayer.stop(); } catch (RuntimeException ignored) {}
            try { castVideoPlayer.release(); } catch (RuntimeException ignored) {}
            castVideoPlayer = null;
        }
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
