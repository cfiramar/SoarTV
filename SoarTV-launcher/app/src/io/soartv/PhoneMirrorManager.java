package io.soartv;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Modular TV-side Phone Mirroring &amp; Casting orchestrator supporting both Android &amp; iPhone
 * with Zero PC Dependency.
 *
 * <p><b>Why:</b> Coordinates native direct Android screen+audio mirroring ({@link PhoneMirrorActivity}
 * over TCP {@value PhoneMirrorProtocol#MIRROR_TCP_PORT}), automatic iPhone/Mac AirPlay receiver
 * detection across TV brands, Google Cast discovery metadata, and zero-app Wi-Fi Camera Roll
 * photo/video casting for guests and iOS users — while persisting cross-process session state
 * atomically between {@code :home} and {@code :mirror}.
 */
public final class PhoneMirrorManager {
    private static final String STATE_FILENAME = "phone_mirror_state.json";
    private static final String ALBUM_FILENAME = "phone_mirror_album.json";
    private static final String UPLOAD_DIR = "mirror_cast";
    public static final int MAX_RETAINED_UPLOADS = 60;
    public static final int MAX_ALBUM_ITEMS = 60;

    public static final String MODE_IDLE = "idle";
    public static final String MODE_WAITING = "waiting";
    public static final String MODE_SCREEN = "screen";
    public static final String MODE_PHOTO = "photo";
    public static final String MODE_VIDEO = "video";

    /** Immutable descriptor for a detected AirPlay / Miracast receiver app installed on the TV. */
    public static final class ReceiverAppInfo {
        public final String packageName;
        public final String displayName;
        public final boolean supportsAirPlay;
        public final boolean supportsMiracast;
        public final boolean builtIn;

        public ReceiverAppInfo(
                String packageName,
                String displayName,
                boolean supportsAirPlay,
                boolean supportsMiracast,
                boolean builtIn) {
            this.packageName = packageName == null ? "" : packageName;
            this.displayName = displayName == null ? "" : displayName;
            this.supportsAirPlay = supportsAirPlay;
            this.supportsMiracast = supportsMiracast;
            this.builtIn = builtIn;
        }
    }

    /** Immutable single photo or video item inside an active multi-item Cast Album. */
    public static final class CastAlbumItem {
        public final String id;
        public final String kind;
        public final String title;
        public final String filePath;
        public final long bytes;

        public CastAlbumItem(String id, String kind, String title, String filePath, long bytes) {
            this.id = id == null ? "" : id;
            this.kind = "video".equalsIgnoreCase(kind) ? MODE_VIDEO : MODE_PHOTO;
            this.title = title == null ? "" : title;
            this.filePath = filePath == null ? "" : filePath;
            this.bytes = Math.max(0L, bytes);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("kind", kind);
            m.put("title", title);
            m.put("filePath", filePath);
            m.put("bytes", bytes);
            return m;
        }

        public static CastAlbumItem fromMap(Map<String, Object> m) {
            if (m == null) return null;
            String path = CloudVaultCrypto.JsonCodec.optString(m, "filePath", "");
            if (path.isEmpty()) return null;
            return new CastAlbumItem(
                    CloudVaultCrypto.JsonCodec.optString(m, "id", ""),
                    CloudVaultCrypto.JsonCodec.optString(m, "kind", MODE_PHOTO),
                    CloudVaultCrypto.JsonCodec.optString(m, "title", ""),
                    path,
                    optLong(m, "bytes", 0L));
        }
    }

    /** Immutable cross-process snapshot of an uploaded Cast Photo/Video Album on the TV. */
    public static final class CastAlbumSnapshot {
        public final String albumId;
        public final int currentIndex;
        public final List<CastAlbumItem> items;

        public CastAlbumSnapshot(String albumId, int currentIndex, List<CastAlbumItem> items) {
            this.albumId = albumId == null ? "" : albumId;
            List<CastAlbumItem> copy = items == null ? new ArrayList<>() : new ArrayList<>(items);
            this.items = Collections.unmodifiableList(copy);
            this.currentIndex = copy.isEmpty() ? -1 : PhoneMirrorProtocol.clampAlbumIndex(currentIndex, copy.size(), false);
        }

        public static CastAlbumSnapshot empty() {
            return new CastAlbumSnapshot("", -1, Collections.emptyList());
        }

        public int size() {
            return items.size();
        }

        public CastAlbumItem currentItem() {
            if (currentIndex < 0 || currentIndex >= items.size()) return null;
            return items.get(currentIndex);
        }

        public String toJsonString() {
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("albumId", albumId);
            root.put("currentIndex", currentIndex);
            List<Object> arr = new ArrayList<>(items.size());
            for (CastAlbumItem it : items) {
                arr.add(it.toMap());
            }
            root.put("items", arr);
            return CloudVaultCrypto.JsonCodec.toJsonObjectString(root);
        }

        @SuppressWarnings("unchecked")
        public static CastAlbumSnapshot fromJsonString(String json) {
            if (json == null || json.trim().isEmpty()) return empty();
            try {
                Map<String, Object> o = CloudVaultCrypto.JsonCodec.parseJsonObject(json);
                String aid = CloudVaultCrypto.JsonCodec.optString(o, "albumId", "");
                int idx = CloudVaultCrypto.JsonCodec.optInt(o, "currentIndex", 0);
                List<CastAlbumItem> list = new ArrayList<>();
                Object rawItems = o.get("items");
                if (rawItems instanceof List<?>) {
                    for (Object el : (List<?>) rawItems) {
                        if (el instanceof Map<?, ?>) {
                            CastAlbumItem it = CastAlbumItem.fromMap((Map<String, Object>) el);
                            if (it != null) list.add(it);
                        }
                    }
                }
                return new CastAlbumSnapshot(aid, idx, list);
            } catch (RuntimeException ignored) {
                return empty();
            }
        }
    }

    /** Immutable cross-process snapshot of the active or armed Phone Mirroring session. */
    public static final class MirrorSessionState {
        public final boolean active;
        public final String mode;
        public final String sessionToken;
        public final String deviceName;
        public final String platform;
        public final String quality;
        public final boolean audioEnabled;
        public final int videoWidth;
        public final int videoHeight;
        public final String mediaTitle;
        public final String mediaPath;
        public final long updatedAtMs;
        public final String albumId;
        public final int albumIndex;
        public final int albumTotal;
        public final boolean mediaPaused;
        public final long mediaPositionMs;
        public final long mediaDurationMs;
        public final int photoRotationDeg;

        public MirrorSessionState(
                boolean active,
                String mode,
                String sessionToken,
                String deviceName,
                String platform,
                String quality,
                boolean audioEnabled,
                int videoWidth,
                int videoHeight,
                String mediaTitle,
                String mediaPath,
                long updatedAtMs) {
            this(active, mode, sessionToken, deviceName, platform, quality, audioEnabled,
                    videoWidth, videoHeight, mediaTitle, mediaPath, updatedAtMs,
                    "", -1, 0, false, 0L, 0L, 0);
        }

        public MirrorSessionState(
                boolean active,
                String mode,
                String sessionToken,
                String deviceName,
                String platform,
                String quality,
                boolean audioEnabled,
                int videoWidth,
                int videoHeight,
                String mediaTitle,
                String mediaPath,
                long updatedAtMs,
                String albumId,
                int albumIndex,
                int albumTotal,
                boolean mediaPaused,
                long mediaPositionMs,
                long mediaDurationMs,
                int photoRotationDeg) {
            this.active = active;
            this.mode = (mode == null || mode.isEmpty()) ? MODE_IDLE : mode;
            this.sessionToken = sessionToken == null ? "" : sessionToken;
            this.deviceName = deviceName == null ? "" : deviceName;
            this.platform = platform == null ? "" : platform;
            this.quality = (quality == null || quality.isEmpty()) ? "1080p" : quality;
            this.audioEnabled = audioEnabled;
            this.videoWidth = Math.max(0, videoWidth);
            this.videoHeight = Math.max(0, videoHeight);
            this.mediaTitle = mediaTitle == null ? "" : mediaTitle;
            this.mediaPath = mediaPath == null ? "" : mediaPath;
            this.updatedAtMs = updatedAtMs;
            this.albumId = albumId == null ? "" : albumId;
            this.albumIndex = albumIndex;
            this.albumTotal = Math.max(0, albumTotal);
            this.mediaPaused = mediaPaused;
            this.mediaPositionMs = Math.max(0L, mediaPositionMs);
            this.mediaDurationMs = Math.max(0L, mediaDurationMs);
            this.photoRotationDeg = ((photoRotationDeg % 360) + 360) % 360;
        }

        public static MirrorSessionState idle() {
            return new MirrorSessionState(false, MODE_IDLE, "", "", "", "1080p", true, 0, 0, "", "", 0L);
        }

        public String toJsonString() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("active", active);
            m.put("mode", mode);
            m.put("sessionToken", sessionToken);
            m.put("deviceName", deviceName);
            m.put("platform", platform);
            m.put("quality", quality);
            m.put("audioEnabled", audioEnabled);
            m.put("videoWidth", videoWidth);
            m.put("videoHeight", videoHeight);
            m.put("mediaTitle", mediaTitle);
            m.put("mediaPath", mediaPath);
            m.put("updatedAtMs", updatedAtMs);
            m.put("albumId", albumId);
            m.put("albumIndex", albumIndex);
            m.put("albumTotal", albumTotal);
            m.put("mediaPaused", mediaPaused);
            m.put("mediaPositionMs", mediaPositionMs);
            m.put("mediaDurationMs", mediaDurationMs);
            m.put("photoRotationDeg", photoRotationDeg);
            return CloudVaultCrypto.JsonCodec.toJsonObjectString(m);
        }

        public static MirrorSessionState fromJsonString(String json) {
            if (json == null || json.trim().isEmpty()) return idle();
            try {
                Map<String, Object> o = CloudVaultCrypto.JsonCodec.parseJsonObject(json);
                return new MirrorSessionState(
                        CloudVaultCrypto.JsonCodec.optBoolean(o, "active", false),
                        CloudVaultCrypto.JsonCodec.optString(o, "mode", MODE_IDLE),
                        CloudVaultCrypto.JsonCodec.optString(o, "sessionToken", ""),
                        CloudVaultCrypto.JsonCodec.optString(o, "deviceName", ""),
                        CloudVaultCrypto.JsonCodec.optString(o, "platform", ""),
                        CloudVaultCrypto.JsonCodec.optString(o, "quality", "1080p"),
                        CloudVaultCrypto.JsonCodec.optBoolean(o, "audioEnabled", true),
                        CloudVaultCrypto.JsonCodec.optInt(o, "videoWidth", 0),
                        CloudVaultCrypto.JsonCodec.optInt(o, "videoHeight", 0),
                        CloudVaultCrypto.JsonCodec.optString(o, "mediaTitle", ""),
                        CloudVaultCrypto.JsonCodec.optString(o, "mediaPath", ""),
                        optLong(o, "updatedAtMs", 0L),
                        CloudVaultCrypto.JsonCodec.optString(o, "albumId", ""),
                        CloudVaultCrypto.JsonCodec.optInt(o, "albumIndex", -1),
                        CloudVaultCrypto.JsonCodec.optInt(o, "albumTotal", 0),
                        CloudVaultCrypto.JsonCodec.optBoolean(o, "mediaPaused", false),
                        optLong(o, "mediaPositionMs", 0L),
                        optLong(o, "mediaDurationMs", 0L),
                        CloudVaultCrypto.JsonCodec.optInt(o, "photoRotationDeg", 0));
            } catch (RuntimeException ignored) {
                return idle();
            }
        }
    }

    /** Priority-ordered catalog of built-in and free/popular AirPlay &amp; Miracast receivers for Android TV. */
    private static final List<ReceiverAppInfo> KNOWN_RECEIVERS;
    static {
        List<ReceiverAppInfo> list = new ArrayList<>();
        // Built-in OEM AirPlay / Multi-Cast receivers
        list.add(new ReceiverAppInfo("com.sony.dtv.airplayapp", "Sony AirPlay", true, false, true));
        list.add(new ReceiverAppInfo("com.tcl.airplay", "TCL AirPlay", true, false, true));
        list.add(new ReceiverAppInfo("com.hisense.airplay", "Hisense AirPlay", true, false, true));
        list.add(new ReceiverAppInfo("com.xiaomi.mitv.mcast", "Mi Cast", true, true, true));
        list.add(new ReceiverAppInfo("com.xiaomi.mcast", "Mi Cast", true, true, true));
        // Free open-source AirPlay 2 receivers (UxPlay / PhairPlay)
        list.add(new ReceiverAppInfo("io.github.jqssun.airplay", "AirPlay Receiver", true, false, false));
        list.add(new ReceiverAppInfo("com.github.jqssun.airplay", "AirPlay Receiver", true, false, false));
        list.add(new ReceiverAppInfo("com.uxplay.android", "UxPlay AirPlay", true, false, false));
        list.add(new ReceiverAppInfo("com.phairplay.tv", "PhairPlay", true, false, false));
        // Popular Play Store AirPlay / Cast receivers
        list.add(new ReceiverAppInfo("com.ionitech.airscreen", "AirScreen", true, true, false));
        list.add(new ReceiverAppInfo("com.waxrain.airplaydmr3", "AirPin", true, false, false));
        list.add(new ReceiverAppInfo("com.waxrain.airplaydmr2", "AirPin", true, false, false));
        list.add(new ReceiverAppInfo("com.waxrain.airplaydmr", "AirPin", true, false, false));
        list.add(new ReceiverAppInfo("com.pigeoncast.tv", "PigeonCast", true, false, false));
        list.add(new ReceiverAppInfo("com.apowersoft.mirror.tv", "ApowerMirror", true, true, false));
        // Built-in Miracast receivers (e.g. AOSP projectors)
        list.add(new ReceiverAppInfo("com.softwinner.miracastReceiver", "Miracast", false, true, true));
        list.add(new ReceiverAppInfo("com.mediatek.miracast", "Miracast", false, true, true));
        KNOWN_RECEIVERS = Collections.unmodifiableList(list);
    }

    private static volatile PhoneMirrorManager instance;
    private final Context appContext;
    private final SecureRandom secureRandom = new SecureRandom();

    private PhoneMirrorManager(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public static PhoneMirrorManager get(Context context) {
        PhoneMirrorManager m = instance;
        if (m == null) {
            synchronized (PhoneMirrorManager.class) {
                m = instance;
                if (m == null) {
                    m = new PhoneMirrorManager(context);
                    instance = m;
                }
            }
        }
        return m;
    }

    /** Generates a fresh URL-safe 192-bit cryptographic session token. */
    public String generateSessionToken() {
        byte[] raw = new byte[24];
        secureRandom.nextBytes(raw);
        return Base64.encodeToString(raw, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    /** Reads the latest cross-process mirror session state (never returns null). */
    public MirrorSessionState loadState() {
        File file = new File(appContext.getFilesDir(), STATE_FILENAME);
        if (!file.isFile()) return MirrorSessionState.idle();
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) Math.min(file.length(), 16384)];
            int n = in.read(buf);
            if (n <= 0) return MirrorSessionState.idle();
            return MirrorSessionState.fromJsonString(new String(buf, 0, n, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException ignored) {
            return MirrorSessionState.idle();
        }
    }

    /** Persists the current mirror session state atomically so {@code :home} and {@code :mirror} stay in sync. */
    public synchronized void saveState(MirrorSessionState state) {
        MirrorSessionState safe = state == null ? MirrorSessionState.idle() : state;
        File target = new File(appContext.getFilesDir(), STATE_FILENAME);
        File tmp = new File(appContext.getFilesDir(), STATE_FILENAME + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(safe.toJsonString().getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException ignored) {
            return;
        }
        if (!tmp.renameTo(target)) {
            // Fallback direct write if rename across filesystem fails
            try (FileOutputStream out = new FileOutputStream(target)) {
                out.write(safe.toJsonString().getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
            tmp.delete();
        }
    }

    /**
     * Arms (or reuses an existing armed) direct mirroring session token and returns the updated state.
     */
    public synchronized MirrorSessionState armMirrorSession(String deviceName, String platform, String quality, boolean audioEnabled) {
        MirrorSessionState existing = loadState();
        String token = (!existing.sessionToken.isEmpty()
                && (MODE_WAITING.equals(existing.mode) || MODE_SCREEN.equals(existing.mode)))
                ? existing.sessionToken
                : generateSessionToken();
        MirrorSessionState next = new MirrorSessionState(
                true,
                MODE_WAITING,
                token,
                deviceName == null ? "" : deviceName.trim(),
                platform == null ? "" : platform.trim(),
                PhoneMirrorProtocol.resolveQualityPreset(quality).id,
                audioEnabled,
                0,
                0,
                "",
                "",
                System.currentTimeMillis());
        saveState(next);
        return next;
    }

    /** Resets session state cleanly to idle and clears any active cast album queue. */
    public synchronized void clearSession() {
        saveState(MirrorSessionState.idle());
        clearAlbum();
    }

    /** Reads the active Cast Photo/Video Album snapshot across processes (never returns null). */
    public CastAlbumSnapshot loadAlbum() {
        File file = new File(appContext.getFilesDir(), ALBUM_FILENAME);
        if (!file.isFile()) return CastAlbumSnapshot.empty();
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) Math.min(file.length(), 128 * 1024)];
            int n = in.read(buf);
            if (n <= 0) return CastAlbumSnapshot.empty();
            return CastAlbumSnapshot.fromJsonString(new String(buf, 0, n, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException ignored) {
            return CastAlbumSnapshot.empty();
        }
    }

    /** Persists the active Cast Photo/Video Album atomically between {@code :home} and {@code :mirror}. */
    public synchronized void saveAlbum(CastAlbumSnapshot snapshot) {
        CastAlbumSnapshot safe = snapshot == null ? CastAlbumSnapshot.empty() : snapshot;
        File target = new File(appContext.getFilesDir(), ALBUM_FILENAME);
        File tmp = new File(appContext.getFilesDir(), ALBUM_FILENAME + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(safe.toJsonString().getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException ignored) {
            return;
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream out = new FileOutputStream(target)) {
                out.write(safe.toJsonString().getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
            tmp.delete();
        }
    }

    /** Clears the persisted Cast Photo/Video Album. */
    public synchronized void clearAlbum() {
        saveAlbum(CastAlbumSnapshot.empty());
    }

    /**
     * Adds an uploaded photo or video into the active Cast Album (starting a new album when
     * {@code batchId} changes and {@code append} is {@code false}), returning the updated snapshot.
     */
    public synchronized CastAlbumSnapshot addAlbumItem(
            String batchId, CastAlbumItem item, boolean append, boolean selectNewItem) {
        CastAlbumSnapshot cur = loadAlbum();
        String effBatch = (batchId == null || batchId.trim().isEmpty())
                ? ("alb_" + System.currentTimeMillis())
                : batchId.trim();
        boolean sameAlbum = append || (!cur.albumId.isEmpty() && cur.albumId.equals(effBatch));
        List<CastAlbumItem> nextItems = new ArrayList<>();
        if (sameAlbum) {
            for (CastAlbumItem existing : cur.items) {
                if (existing != null && new File(existing.filePath).isFile()) {
                    nextItems.add(existing);
                }
            }
            if (effBatch.startsWith("alb_") && !cur.albumId.isEmpty()) {
                effBatch = cur.albumId;
            }
        }
        if (nextItems.size() >= MAX_ALBUM_ITEMS) {
            nextItems.remove(0);
        }
        nextItems.add(item);
        int nextIdx;
        if (selectNewItem || !sameAlbum || cur.currentIndex < 0) {
            nextIdx = nextItems.size() - 1;
        } else {
            nextIdx = PhoneMirrorProtocol.clampAlbumIndex(cur.currentIndex, nextItems.size(), false);
        }
        CastAlbumSnapshot updated = new CastAlbumSnapshot(effBatch, nextIdx, nextItems);
        saveAlbum(updated);
        return updated;
    }

    /** Selects a specific 0-based index in the active Cast Album (clamped cleanly). */
    public synchronized CastAlbumSnapshot selectAlbumIndex(int index) {
        CastAlbumSnapshot cur = loadAlbum();
        if (cur.items.isEmpty()) return cur;
        int nextIdx = PhoneMirrorProtocol.clampAlbumIndex(index, cur.items.size(), false);
        CastAlbumSnapshot updated = new CastAlbumSnapshot(cur.albumId, nextIdx, cur.items);
        saveAlbum(updated);
        return updated;
    }

    /** Steps forward (+1) or backward (-1) in the active Cast Album with smooth wrap-around. */
    public synchronized CastAlbumSnapshot stepAlbumIndex(int delta) {
        CastAlbumSnapshot cur = loadAlbum();
        if (cur.items.isEmpty()) return cur;
        int base = cur.currentIndex < 0 ? 0 : cur.currentIndex;
        int nextIdx = PhoneMirrorProtocol.clampAlbumIndex(base + delta, cur.items.size(), true);
        CastAlbumSnapshot updated = new CastAlbumSnapshot(cur.albumId, nextIdx, cur.items);
        saveAlbum(updated);
        return updated;
    }

    /** Returns the best installed AirPlay-capable receiver on this TV, or {@code null} if none is installed. */
    public ReceiverAppInfo findInstalledAirPlayReceiver() {
        List<String> installed = new ArrayList<>();
        PackageManager pm = appContext.getPackageManager();
        for (ReceiverAppInfo info : KNOWN_RECEIVERS) {
            try {
                pm.getPackageInfo(info.packageName, 0);
                installed.add(info.packageName);
            } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            }
        }
        return selectBestAirPlayReceiver(installed);
    }

    /** Pure JVM-testable selector returning the highest-priority AirPlay receiver among {@code installedPackages}. */
    public static ReceiverAppInfo selectBestAirPlayReceiver(Collection<String> installedPackages) {
        if (installedPackages == null || installedPackages.isEmpty()) return null;
        for (ReceiverAppInfo candidate : KNOWN_RECEIVERS) {
            if (!candidate.supportsAirPlay) continue;
            for (String pkg : installedPackages) {
                if (candidate.packageName.equalsIgnoreCase(pkg)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    /** Returns {@code true} if Google Cast Built-In ({@code com.google.android.apps.mediashell}) is present. */
    public boolean isGoogleCastBuiltInPresent() {
        try {
            appContext.getPackageManager().getPackageInfo("com.google.android.apps.mediashell", 0);
            return true;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return false;
        }
    }

    /** Launches the detected AirPlay receiver app on the TV; returns {@code true} if launched. */
    public boolean launchAirPlayReceiver() {
        ReceiverAppInfo receiver = findInstalledAirPlayReceiver();
        if (receiver == null) return false;
        try {
            PackageManager pm = appContext.getPackageManager();
            Intent launch = pm.getLeanbackLaunchIntentForPackage(receiver.packageName);
            if (launch == null) launch = pm.getLaunchIntentForPackage(receiver.packageName);
            if (launch == null) return false;
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appContext.startActivity(launch);
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** Opens Google Play Store search for free AirPlay Receiver apps on the TV. */
    public boolean openAirPlayPlayStoreSearch() {
        try {
            Intent market = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("market://search?q=AirPlay+Receiver"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appContext.startActivity(market);
            return true;
        } catch (RuntimeException ignored) {
            try {
                Intent web = new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/search?q=AirPlay+Receiver&c=apps"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                appContext.startActivity(web);
                return true;
            } catch (RuntimeException ignored2) {
                return false;
            }
        }
    }

    /** Allocates a clean cache file for a direct Wi-Fi photo/video cast upload and prunes older temp uploads. */
    public synchronized File allocateCastUploadFile(String kind, String mimeType, String originalFilename) throws IOException {
        File dir = new File(appContext.getCacheDir(), UPLOAD_DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Could not create mirror_cast cache directory");
        }
        pruneOldUploads(dir);
        String ext = PhoneMirrorProtocol.safeExtensionForUpload(kind, mimeType, originalFilename);
        File target = new File(dir, "cast_" + System.currentTimeMillis() + "_" + Math.abs(secureRandom.nextInt(100_000)) + ext);
        return target;
    }

    private static void pruneOldUploads(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length < MAX_RETAINED_UPLOADS) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        int toDelete = files.length - (MAX_RETAINED_UPLOADS - 1);
        for (int i = 0; i < toDelete && i < files.length; i++) {
            files[i].delete();
        }
    }

    /** Builds the structured JSON status for {@code GET /api/mirror/status} and Companion Remote UI. */
    public JSONObject buildStatusJson(String lanBaseUrl) throws JSONException {
        MirrorSessionState st = loadState();
        TvDeviceIdentity id = TvDeviceIdentity.get(appContext);
        ReceiverAppInfo airPlay = findInstalledAirPlayReceiver();

        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("tvName", id.getDeviceName());
        out.put("lanUrl", lanBaseUrl == null ? "" : lanBaseUrl);
        out.put("quickCastUrl", (lanBaseUrl == null || lanBaseUrl.isEmpty()) ? "" : (lanBaseUrl + "/mirror"));
        out.put("tcpPort", PhoneMirrorProtocol.MIRROR_TCP_PORT);
        out.put("googleCastAvailable", isGoogleCastBuiltInPresent());
        out.put("airPlayAvailable", airPlay != null);
        out.put("airPlayAppName", airPlay != null ? airPlay.displayName : "");
        out.put("airPlayPackage", airPlay != null ? airPlay.packageName : "");

        JSONObject session = new JSONObject();
        session.put("active", st.active);
        session.put("mode", st.mode);
        session.put("deviceName", st.deviceName);
        session.put("platform", st.platform);
        session.put("quality", st.quality);
        session.put("audioEnabled", st.audioEnabled);
        session.put("videoWidth", st.videoWidth);
        session.put("videoHeight", st.videoHeight);
        session.put("mediaTitle", st.mediaTitle);
        session.put("updatedAtMs", st.updatedAtMs);
        CastAlbumSnapshot album = loadAlbum();
        int effectiveTotal = album.size() > 0 ? album.size() : st.albumTotal;
        int effectiveIdx = album.size() > 0 ? album.currentIndex : st.albumIndex;
        session.put("albumId", !album.albumId.isEmpty() ? album.albumId : st.albumId);
        session.put("albumIndex", effectiveIdx);
        session.put("albumTotal", effectiveTotal);
        session.put("mediaPaused", st.mediaPaused);
        session.put("mediaPositionMs", st.mediaPositionMs);
        session.put("mediaDurationMs", st.mediaDurationMs);
        session.put("photoRotationDeg", st.photoRotationDeg);
        JSONArray albumArr = new JSONArray();
        for (int i = 0; i < album.items.size(); i++) {
            CastAlbumItem it = album.items.get(i);
            JSONObject itemObj = new JSONObject();
            itemObj.put("id", it.id);
            itemObj.put("kind", it.kind);
            itemObj.put("title", it.title);
            itemObj.put("index", i);
            albumArr.put(itemObj);
        }
        session.put("albumItems", albumArr);
        out.put("session", session);
        return out;
    }

    /**
     * Builds the zero-app Liquid Glass Quick Cast web page served at {@code http://<TV_IP>:8484/mirror}
     * so any iPhone or Android user who scans the TV's QR code can immediately mirror or cast photos,
     * videos, and links with zero login and zero emojis.
     */
    public static String buildQuickCastWebPageHtml(
            String tvName,
            String lanUrl,
            String airPlayAppName,
            boolean hasAirPlay,
            String quickToken) {
        String safeTv = escapeHtml(tvName == null || tvName.isEmpty() ? "SoarTV" : tvName);
        String safeAirPlay = escapeHtml(airPlayAppName == null ? "" : airPlayAppName);
        String safeTok = escapeJs(quickToken == null ? "" : quickToken);
        String airPlayCard = hasAirPlay
                ? "<div class=\"card\"><div class=\"row\"><div class=\"badge\">iPhone &amp; Mac</div>"
                  + "<span class=\"dot ok\"></span><span class=\"meta\">" + safeAirPlay + " Ready</span></div>"
                  + "<p class=\"desc\">Tap below to wake AirPlay on " + safeTv + ", then swipe down <strong>Control Center &rarr; Screen Mirroring</strong> on your iPhone.</p>"
                  + "<button class=\"btn primary\" onclick=\"wakeAirPlay()\">Activate AirPlay on TV</button></div>"
                : "<div class=\"card\"><div class=\"row\"><div class=\"badge\">iPhone &amp; Mac</div>"
                  + "<span class=\"meta\">Camera Roll &amp; AirPlay</span></div>"
                  + "<p class=\"desc\">Cast any photo or video from your iPhone below right now. For full iPhone screen mirroring, install a free AirPlay Receiver app on your TV from the TV's Mirror tab.</p></div>";

        return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"/>"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,viewport-fit=cover\"/>"
                + "<title>Cast to " + safeTv + " · SoarTV</title>"
                + "<style>"
                + "*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}"
                + "body{margin:0;min-height:100dvh;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;"
                + "color:#fff;background:radial-gradient(circle at 14% 12%,#4a2370 0%,#181c3a 42%,#0b325a 78%,#0e1222 100%);"
                + "padding:20px 16px 36px;display:flex;justify-content:center}"
                + ".wrap{width:100%;max-width:460px;display:flex;flex-direction:column;gap:14px}"
                + ".hdr{padding:8px 4px 2px}.title{font-size:24px;font-weight:700;letter-spacing:-.02em;margin:0}"
                + ".sub{font-size:13.5px;color:rgba(255,255,255,.76);margin:6px 0 0}"
                + ".card{background:rgba(255,255,255,.10);border:1px solid rgba(255,255,255,.18);border-radius:20px;"
                + "padding:16px;backdrop-filter:blur(22px);-webkit-backdrop-filter:blur(22px);display:flex;flex-direction:column;gap:10px}"
                + ".row{display:flex;align-items:center;gap:8px;flex-wrap:wrap}"
                + ".badge{font-size:11px;font-weight:700;text-transform:uppercase;letter-spacing:.06em;"
                + "padding:4px 9px;border-radius:999px;background:rgba(255,255,255,.14);color:#fff}"
                + ".dot{width:8px;height:8px;border-radius:50%;display:inline-block}.dot.ok{background:#34d399}"
                + ".meta{font-size:12.5px;color:#d1d1d6;font-weight:600}"
                + ".desc{margin:0;font-size:13.5px;line-height:1.45;color:rgba(255,255,255,.84)}"
                + ".btn{width:100%;border:1px solid rgba(255,255,255,.22);border-radius:14px;padding:13px 16px;"
                + "font-size:15px;font-weight:700;color:#fff;background:rgba(255,255,255,.14);cursor:pointer;text-align:center;text-decoration:none;display:block}"
                + ".btn.primary{background:#fff;color:#111420;border-color:#fff}"
                + ".btn.danger{background:rgba(239,68,68,.24);border-color:rgba(248,113,113,.45);color:#fecaca}"
                + "input[type=url]{width:100%;padding:12px 14px;border-radius:12px;border:1px solid rgba(255,255,255,.22);"
                + "background:rgba(10,14,26,.45);color:#fff;font-size:15px;outline:none}"
                + "#status{min-height:20px;font-size:13px;color:#93c5fd;text-align:center;font-weight:600}"
                + "</style></head><body><div class=\"wrap\">"
                + "<div class=\"hdr\"><h1 class=\"title\">Cast to " + safeTv + "</h1>"
                + "<p class=\"sub\">Fast local Wi-Fi casting for iPhone &amp; Android — zero login required.</p></div>"
                + "<div id=\"status\"></div>"
                + "<div class=\"card\"><div class=\"row\"><div class=\"badge\">Photos &amp; Videos</div>"
                + "<span class=\"meta\">Single or Multi-Photo Album</span></div>"
                + "<p class=\"desc\">Pick 1 or up to 50 photos &amp; videos from your phone to show in full 4K on " + safeTv + ".</p>"
                + "<input id=\"fileInput\" type=\"file\" accept=\"image/*,video/*\" multiple style=\"display:none\" onchange=\"uploadSelected(this)\"/>"
                + "<button class=\"btn primary\" onclick=\"document.getElementById('fileInput').click()\">Choose Photos or Videos</button>"
                + "<div id=\"albumCtrl\" style=\"display:none;gap:8px;flex-wrap:wrap\">"
                + "<button class=\"btn\" style=\"flex:1;min-width:90px\" onclick=\"mirrorAct('prev')\">Prev</button>"
                + "<button class=\"btn\" style=\"flex:1;min-width:90px\" onclick=\"mirrorAct('rotate')\">Rotate</button>"
                + "<button class=\"btn\" style=\"flex:1;min-width:90px\" onclick=\"mirrorAct('next')\">Next</button></div>"
                + "<button class=\"btn danger\" onclick=\"stopMirror()\">Stop Casting on TV</button></div>"
                + airPlayCard
                + "<div class=\"card\"><div class=\"row\"><div class=\"badge\">Android Full Mirror</div>"
                + "<span class=\"meta\">60fps Screen + Audio</span></div>"
                + "<p class=\"desc\">Mirror your full Android screen &amp; audio in 1 tap using the native SoarTV Remote app.</p>"
                + "<a class=\"btn\" href=\"/SoarTV-Remote.apk\">Download SoarTV Remote (Android)</a></div>"
                + "<div class=\"card\"><div class=\"row\"><div class=\"badge\">Web &amp; YouTube Link</div></div>"
                + "<input id=\"linkInput\" type=\"url\" placeholder=\"Paste YouTube or video URL...\"/>"
                + "<button class=\"btn\" onclick=\"castLink()\">Open on TV</button></div>"
                + "</div><script>"
                + "var QT='" + safeTok + "';"
                + "function setSt(m){document.getElementById('status').textContent=m||'';}"
                + "function hdrs(ct){var h={};if(ct)h['Content-Type']=ct;if(QT)h['X-SoarTV-Mirror-Token']=QT;return h;}"
                + "function mirrorAct(a){fetch('/api/mirror/action',{method:'POST',headers:hdrs('application/json'),body:JSON.stringify({action:a,token:QT})}).catch(function(){});}"
                + "function uploadSelected(inp){if(!inp.files||!inp.files.length)return;"
                + "var files=[];for(var i=0;i<inp.files.length&&i<50;i++){files.push(inp.files[i]);}"
                + "var bid='web_'+Date.now();var idx=0;"
                + "var ac=document.getElementById('albumCtrl');if(ac)ac.style.display=files.length>1?'flex':'none';"
                + "function next(){if(idx>=files.length){setSt(files.length>1?('Album ready on TV ('+files.length+' items)'):('Now showing on TV: '+files[0].name));inp.value='';return;}"
                + "var f=files[idx];var show=(idx===0)?'1':'0';"
                + "setSt(idx===0?('Sending '+f.name+' to TV...'):('Caching album '+(idx+1)+'/'+files.length+'...'));"
                + "var u='/api/mirror/upload?name='+encodeURIComponent(f.name)+'&batchId='+encodeURIComponent(bid)+'&show='+show+(QT?'&token='+encodeURIComponent(QT):'');"
                + "fetch(u,{method:'POST',headers:hdrs(f.type||'application/octet-stream'),body:f})"
                + ".then(function(r){return r.json();}).then(function(j){if(j&&j.ok){idx++;next();}else{setSt('Upload failed: '+(j&&j.error||'error'));inp.value='';}})"
                + ".catch(function(){setSt('Could not reach TV over Wi-Fi.');inp.value='';});}"
                + "next();}"
                + "function wakeAirPlay(){setSt('Activating AirPlay on TV...');"
                + "fetch('/api/mirror/action',{method:'POST',headers:hdrs('application/json'),body:JSON.stringify({action:'launch_airplay',token:QT})})"
                + ".then(function(r){return r.json();}).then(function(j){"
                + "setSt(j&&j.ok?'AirPlay active! Open Control Center -> Screen Mirroring on your iPhone.':'AirPlay receiver not installed on TV.');})"
                + ".catch(function(){setSt('Could not reach TV.');});}"
                + "function castLink(){var v=(document.getElementById('linkInput').value||'').trim();if(!v)return;"
                + "setSt('Opening link on TV...');"
                + "fetch('/api/mirror/action',{method:'POST',headers:hdrs('application/json'),body:JSON.stringify({action:'cast_url',url:v,token:QT})})"
                + ".then(function(r){return r.json();}).then(function(j){"
                + "setSt(j&&j.ok?'Opened on TV!':'Invalid link.');if(j&&j.ok)document.getElementById('linkInput').value='';})"
                + ".catch(function(){setSt('Could not reach TV.');});}"
                + "function stopMirror(){fetch('/api/mirror/action',{method:'POST',headers:hdrs('application/json'),body:JSON.stringify({action:'stop',token:QT})})"
                + ".then(function(){setSt('Stopped casting on TV.');}).catch(function(){});}"
                + "</script></body></html>";
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String escapeJs(String s) {
        return s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "").replace("\r", "");
    }

    private static long optLong(Map<String, Object> o, String key, long def) {
        if (o == null || !o.containsKey(key) || o.get(key) == null) return def;
        Object v = o.get(key);
        if (v instanceof Number) return ((Number) v).longValue();
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException ignored) {
            return def;
        }
    }
}
