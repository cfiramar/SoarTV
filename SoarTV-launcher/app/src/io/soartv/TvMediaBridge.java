package io.soartv;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.KeyEvent;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Locale;

/**
 * Native TV media session, transport control, volume telemetry, and sleep-timer bridge for the Companion Remote.
 *
 * <p><b>Why:</b> {@link NowPlaying.Watch} only attaches while {@link HomeView} is visible. When a show is playing
 * inside Stremio, YouTube, Netflix, or Spotify, the Dynamic Remote still needs live playback state (title, position,
 * duration, playing/paused state), reliable transport commands (play/pause, rewind, fast-forward, seek), live audio
 * volume/mute readings, and sleep-timer control — with zero PC dependency.
 *
 * <p><b>What:</b> Queries {@link MediaSessionManager#getActiveSessions} via {@link NowPlaying}'s notification listener,
 * extrapolates playback position smoothly, dispatches commands via {@link MediaController.TransportControls} with
 * {@link AudioManager} media-key and loopback ADB fallback, and exposes pure JVM-testable calculation helpers.
 */
public final class TvMediaBridge {

    public static final long DEFAULT_SEEK_STEP_MS = 10_000L;

    private TvMediaBridge() {}

    /** Immutable snapshot of the active TV media playback session. */
    public static final class PlaybackSnapshot {
        public static final PlaybackSnapshot INACTIVE = new PlaybackSnapshot(
                false, "stopped", "", "", "", "", 0L, 0L, 0f,
                false, false, false, false, false, false, false, false);

        public final boolean active;
        public final String state; // "playing", "paused", "buffering", "stopped"
        public final String packageName;
        public final String appLabel;
        public final String title;
        public final String subtitle;
        public final long positionMs;
        public final long durationMs;
        public final float playbackSpeed;
        public final boolean canSeek;
        public final boolean canRewind;
        public final boolean canFastForward;
        public final boolean canSkipNext;
        public final boolean canSkipPrev;
        public final boolean isMusic;
        public final boolean isStremio;
        public final boolean isDrm;

        public PlaybackSnapshot(
                boolean active,
                String state,
                String packageName,
                String appLabel,
                String title,
                String subtitle,
                long positionMs,
                long durationMs,
                float playbackSpeed,
                boolean canSeek,
                boolean canRewind,
                boolean canFastForward,
                boolean canSkipNext,
                boolean canSkipPrev,
                boolean isMusic,
                boolean isStremio,
                boolean isDrm) {
            this.active = active;
            this.state = state != null ? state : "stopped";
            this.packageName = packageName != null ? packageName : "";
            this.appLabel = appLabel != null ? appLabel : "";
            this.title = title != null ? title : "";
            this.subtitle = subtitle != null ? subtitle : "";
            this.positionMs = Math.max(0L, positionMs);
            this.durationMs = Math.max(0L, durationMs);
            this.playbackSpeed = playbackSpeed;
            this.canSeek = canSeek;
            this.canRewind = canRewind;
            this.canFastForward = canFastForward;
            this.canSkipNext = canSkipNext;
            this.canSkipPrev = canSkipPrev;
            this.isMusic = isMusic;
            this.isStremio = isStremio;
            this.isDrm = isDrm;
        }

        public JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("active", active);
            obj.put("state", state);
            obj.put("packageName", packageName);
            obj.put("appLabel", appLabel);
            obj.put("title", title);
            obj.put("subtitle", subtitle);
            obj.put("positionMs", positionMs);
            obj.put("durationMs", durationMs);
            obj.put("playbackSpeed", playbackSpeed);
            obj.put("canSeek", canSeek);
            obj.put("canRewind", canRewind);
            obj.put("canFastForward", canFastForward);
            obj.put("canSkipNext", canSkipNext);
            obj.put("canSkipPrev", canSkipPrev);
            obj.put("isMusic", isMusic);
            obj.put("isStremio", isStremio);
            obj.put("isDrm", isDrm);
            return obj;
        }
    }

    /** Immutable snapshot of TV music-stream volume and mute state. */
    public static final class AudioSnapshot {
        public static final AudioSnapshot DEFAULT = new AudioSnapshot(0, 15, 0, false);

        public final int volume;
        public final int maxVolume;
        public final int volumePercent;
        public final boolean muted;

        public AudioSnapshot(int volume, int maxVolume, int volumePercent, boolean muted) {
            this.volume = Math.max(0, volume);
            this.maxVolume = Math.max(1, maxVolume);
            this.volumePercent = Math.max(0, Math.min(100, volumePercent));
            this.muted = muted;
        }

        public JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("volume", volume);
            obj.put("maxVolume", maxVolume);
            obj.put("volumePercent", volumePercent);
            obj.put("muted", muted);
            return obj;
        }
    }

    /**
     * Pure helper extrapolating live playback position in milliseconds from a {@link PlaybackState} snapshot.
     */
    public static long extrapolatePositionMs(
            long basePositionMs,
            long lastUpdateElapsedMs,
            long nowElapsedMs,
            float speed,
            boolean isPlaying,
            long durationMs) {
        long pos = Math.max(0L, basePositionMs);
        if (isPlaying && lastUpdateElapsedMs > 0L && nowElapsedMs > lastUpdateElapsedMs) {
            float effectiveSpeed = speed > 0f ? speed : 1.0f;
            pos += (long) ((nowElapsedMs - lastUpdateElapsedMs) * effectiveSpeed);
        }
        if (durationMs > 0L && pos > durationMs) {
            pos = durationMs;
        }
        return Math.max(0L, pos);
    }

    /**
     * Maps Android {@link PlaybackState} integer codes into canonical Remote strings.
     */
    public static String mapPlaybackState(int stateCode) {
        switch (stateCode) {
            case PlaybackState.STATE_PLAYING:
                return "playing";
            case PlaybackState.STATE_PAUSED:
                return "paused";
            case PlaybackState.STATE_BUFFERING:
            case PlaybackState.STATE_CONNECTING:
            case PlaybackState.STATE_FAST_FORWARDING:
            case PlaybackState.STATE_REWINDING:
                return "buffering";
            default:
                return "stopped";
        }
    }

    /**
     * Converts remaining media duration into clamped Sleep Timer minutes ({@code [1, SleepTimer.MAX_MINUTES]}).
     */
    public static int computeEndOfShowMinutes(long remainingMs) {
        if (remainingMs <= 0L) return 0;
        long roundedUpMin = (remainingMs + 59_999L) / 60_000L;
        if (roundedUpMin < 1L) return 1;
        return (int) Math.min(SleepTimer.MAX_MINUTES, roundedUpMin);
    }

    /**
     * Captures the highest-priority active or paused TV media session (preferring actively playing sessions
     * over paused sessions, and foreground sessions when tied).
     */
    public static PlaybackSnapshot capturePlayback(Context context, String foregroundPackage) {
        if (context == null) return PlaybackSnapshot.INACTIVE;
        try {
            MediaSessionManager msm = context.getSystemService(MediaSessionManager.class);
            if (msm == null) return PlaybackSnapshot.INACTIVE;
            List<MediaController> sessions = msm.getActiveSessions(NowPlaying.component(context));
            if (sessions == null || sessions.isEmpty()) return PlaybackSnapshot.INACTIVE;

            MediaController chosen = selectBestController(sessions, foregroundPackage);
            if (chosen == null) return PlaybackSnapshot.INACTIVE;

            PlaybackState ps = chosen.getPlaybackState();
            int stateCode = ps != null ? ps.getState() : PlaybackState.STATE_NONE;
            String stateStr = mapPlaybackState(stateCode);
            if ("stopped".equals(stateStr)) {
                return PlaybackSnapshot.INACTIVE;
            }

            String pkg = chosen.getPackageName() != null ? chosen.getPackageName().trim() : "";
            String appLabel = resolveAppLabel(context, pkg);
            MediaMetadata md = chosen.getMetadata();
            String title = "";
            String subtitle = "";
            long durationMs = 0L;
            if (md != null) {
                MediaDescription desc = md.getDescription();
                if (desc != null) {
                    if (!TextUtils.isEmpty(desc.getTitle())) title = desc.getTitle().toString().trim();
                    if (!TextUtils.isEmpty(desc.getSubtitle())) subtitle = desc.getSubtitle().toString().trim();
                }
                if (title.isEmpty()) {
                    CharSequence t = md.getText(MediaMetadata.METADATA_KEY_TITLE);
                    if (t != null) title = t.toString().trim();
                }
                if (subtitle.isEmpty()) {
                    CharSequence a = md.getText(MediaMetadata.METADATA_KEY_ARTIST);
                    if (a != null) subtitle = a.toString().trim();
                }
                durationMs = Math.max(0L, md.getLong(MediaMetadata.METADATA_KEY_DURATION));
            }
            if (title.isEmpty()) {
                title = appLabel.isEmpty() ? pkg : appLabel;
            }

            long basePos = ps != null ? ps.getPosition() : 0L;
            long lastUpd = ps != null ? ps.getLastPositionUpdateTime() : 0L;
            float speed = ps != null ? ps.getPlaybackSpeed() : 1.0f;
            boolean isPlaying = stateCode == PlaybackState.STATE_PLAYING;
            long livePos = extrapolatePositionMs(
                    basePos, lastUpd, SystemClock.elapsedRealtime(), speed, isPlaying, durationMs);

            long actions = ps != null ? ps.getActions() : 0L;
            boolean canSeek = (actions & PlaybackState.ACTION_SEEK_TO) != 0L;
            boolean canRewind = (actions & PlaybackState.ACTION_REWIND) != 0L || canSeek;
            boolean canFastForward = (actions & PlaybackState.ACTION_FAST_FORWARD) != 0L || canSeek;
            boolean canSkipNext = (actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0L;
            boolean canSkipPrev = (actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L;

            boolean isMusic = TvContextTracker.CATEGORY_MUSIC.equals(TvContextTracker.classifyAppCategory(pkg));
            boolean isStremio = TvContextTracker.isStremioPackage(pkg);
            boolean isDrm = TvContextTracker.isKnownDrmApp(pkg);

            // Stremio's MediaSession often leaves METADATA_KEY_DURATION unset (0) even while playing.
            // Fall back to the player duration scraped by StremioUiTracker from Stremio's HUD ("01:17 / 29:09").
            if (durationMs <= 0L && isStremio) {
                long scrapedDur = StremioUiTracker.readCachedPlayerDurationMs(context, title);
                if (scrapedDur > 0L) {
                    durationMs = scrapedDur;
                    if (livePos > durationMs) {
                        livePos = durationMs;
                    }
                }
            }

            return new PlaybackSnapshot(
                    true, stateStr, pkg, appLabel, title, subtitle,
                    livePos, durationMs, speed,
                    canSeek, canRewind, canFastForward, canSkipNext, canSkipPrev,
                    isMusic, isStremio, isDrm
            );
        } catch (SecurityException ignored) {
            return PlaybackSnapshot.INACTIVE;
        } catch (Throwable t) {
            AppLog.w("TvMediaBridge: capturePlayback failed: " + t.getMessage());
            return PlaybackSnapshot.INACTIVE;
        }
    }

    /** Captures live volume level and mute state of {@link AudioManager#STREAM_MUSIC}. */
    public static AudioSnapshot captureAudio(Context context) {
        if (context == null) return AudioSnapshot.DEFAULT;
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return AudioSnapshot.DEFAULT;
            int vol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            boolean muted = am.isStreamMute(AudioManager.STREAM_MUSIC);
            int pct = (int) Math.round((vol * 100.0) / max);
            return new AudioSnapshot(vol, max, pct, muted);
        } catch (Throwable ignored) {
            return AudioSnapshot.DEFAULT;
        }
    }

    /** Sets {@link AudioManager#STREAM_MUSIC} volume by percentage ({@code 0..100}). */
    public static AudioSnapshot setVolumePercent(Context context, int percent) {
        if (context == null) return AudioSnapshot.DEFAULT;
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                int clamped = Math.max(0, Math.min(100, percent));
                int target = (int) Math.round((clamped * max) / 100.0);
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI);
            }
        } catch (Throwable ignored) {
        }
        return captureAudio(context);
    }

    /**
     * Dispatches a media playback action to the active TV {@link MediaController} with graceful fallback to
     * {@link AudioManager#dispatchMediaKeyEvent} and Zero-PC loopback ADB keyevents.
     */
    public static boolean dispatchMediaAction(
            Context context,
            String rawAction,
            long seekPositionMs,
            int stepSeconds,
            String foregroundPackage) {
        if (context == null || rawAction == null) return false;
        String action = rawAction.trim().toLowerCase(Locale.ROOT);
        long stepMs = stepSeconds > 0 ? stepSeconds * 1000L : DEFAULT_SEEK_STEP_MS;

        if ("captions".equals(action)) {
            sendKeycodeAsync(context, KeyEvent.KEYCODE_CAPTIONS);
            return true;
        }
        if ("dim_screensaver".equals(action)) {
            try {
                Intent dream = new Intent(Intent.ACTION_MAIN)
                        .setClassName("com.android.systemui", "com.android.systemui.Somnambulator")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(dream);
                return true;
            } catch (Throwable ignored) {
                // Fallback: trigger dream via loopback ADB
                runAdbShellAsync(context, "am start -n com.android.systemui/.Somnambulator");
                return true;
            }
        }

        MediaController mc = findBestController(context, foregroundPackage);
        if (mc != null) {
            try {
                MediaController.TransportControls tc = mc.getTransportControls();
                PlaybackState ps = mc.getPlaybackState();
                int st = ps != null ? ps.getState() : PlaybackState.STATE_NONE;
                long actions = ps != null ? ps.getActions() : 0L;
                MediaMetadata md = mc.getMetadata();
                long dur = md != null ? Math.max(0L, md.getLong(MediaMetadata.METADATA_KEY_DURATION)) : 0L;
                long livePos = ps != null
                        ? extrapolatePositionMs(ps.getPosition(), ps.getLastPositionUpdateTime(),
                        SystemClock.elapsedRealtime(), ps.getPlaybackSpeed(), st == PlaybackState.STATE_PLAYING, dur)
                        : 0L;

                switch (action) {
                    case "play":
                        tc.play();
                        return true;
                    case "pause":
                        tc.pause();
                        return true;
                    case "toggle":
                    case "play_pause":
                        if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) {
                            tc.pause();
                        } else {
                            tc.play();
                        }
                        return true;
                    case "seek":
                        if (seekPositionMs >= 0L) {
                            long clamped = dur > 0L ? Math.min(dur, seekPositionMs) : seekPositionMs;
                            tc.seekTo(clamped);
                            return true;
                        }
                        return false;
                    case "rewind":
                        if ((actions & PlaybackState.ACTION_SEEK_TO) != 0L) {
                            tc.seekTo(Math.max(0L, livePos - stepMs));
                        } else if ((actions & PlaybackState.ACTION_REWIND) != 0L) {
                            tc.rewind();
                        } else {
                            dispatchMediaKeyFallback(context, KeyEvent.KEYCODE_MEDIA_REWIND);
                        }
                        return true;
                    case "fast_forward":
                    case "forward":
                        if ((actions & PlaybackState.ACTION_SEEK_TO) != 0L) {
                            long target = livePos + stepMs;
                            if (dur > 0L) target = Math.min(dur, target);
                            tc.seekTo(target);
                        } else if ((actions & PlaybackState.ACTION_FAST_FORWARD) != 0L) {
                            tc.fastForward();
                        } else {
                            dispatchMediaKeyFallback(context, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD);
                        }
                        return true;
                    case "next":
                        tc.skipToNext();
                        return true;
                    case "prev":
                    case "previous":
                        tc.skipToPrevious();
                        return true;
                    default:
                        break;
                }
            } catch (Throwable t) {
                AppLog.w("TvMediaBridge: TransportControls failed: " + t.getMessage());
            }
        }

        // Fallback when MediaSession is unavailable or threw an error
        switch (action) {
            case "play":
                dispatchMediaKeyFallback(context, KeyEvent.KEYCODE_MEDIA_PLAY);
                return true;
            case "pause":
                dispatchMediaKeyFallback(context, KeyEvent.KEYCODE_MEDIA_PAUSE);
                return true;
            case "toggle":
            case "play_pause":
                dispatchMediaKeyFallback(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
                return true;
            case "rewind":
                dispatchMediaKeyFallback(context, KeyEvent.KEYCODE_MEDIA_REWIND);
                return true;
            case "fast_forward":
            case "forward":
                dispatchMediaKeyFallback(context, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD);
                return true;
            case "next":
                dispatchMediaKeyFallback(context, KeyEvent.KEYCODE_MEDIA_NEXT);
                return true;
            case "prev":
            case "previous":
                dispatchMediaKeyFallback(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
                return true;
            default:
                return false;
        }
    }

    private static MediaController findBestController(Context context, String foregroundPackage) {
        try {
            MediaSessionManager msm = context.getSystemService(MediaSessionManager.class);
            if (msm == null) return null;
            List<MediaController> sessions = msm.getActiveSessions(NowPlaying.component(context));
            return selectBestController(sessions, foregroundPackage);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static MediaController selectBestController(List<MediaController> sessions, String foregroundPackage) {
        if (sessions == null || sessions.isEmpty()) return null;
        MediaController best = null;
        int bestScore = -1;
        String fg = foregroundPackage != null ? foregroundPackage.trim() : "";
        for (MediaController mc : sessions) {
            if (mc == null) continue;
            PlaybackState ps = mc.getPlaybackState();
            int st = ps != null ? ps.getState() : PlaybackState.STATE_NONE;
            String mapped = mapPlaybackState(st);
            if ("stopped".equals(mapped)) continue;
            int score = 0;
            if ("playing".equals(mapped) || "buffering".equals(mapped)) score += 10;
            else if ("paused".equals(mapped)) score += 5;
            if (!fg.isEmpty() && fg.equals(mc.getPackageName())) score += 20;
            if (score > bestScore) {
                bestScore = score;
                best = mc;
            }
        }
        return best;
    }

    private static void dispatchMediaKeyFallback(Context context, int keyCode) {
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                long now = SystemClock.uptimeMillis();
                am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
                return;
            }
        } catch (Throwable ignored) {
        }
        sendKeycodeAsync(context, keyCode);
    }

    private static void sendKeycodeAsync(Context context, int keyCode) {
        runAdbShellAsync(context, "input keyevent " + keyCode);
    }

    private static void runAdbShellAsync(Context context, String cmd) {
        final Context app = context.getApplicationContext();
        Thread t = new Thread(() -> {
            try (Adb adb = Adb.connectSignedOnly(app)) {
                if (adb != null) {
                    adb.shell(cmd);
                }
            } catch (Throwable ignored) {
            }
        }, "soartv-media-adb");
        t.setDaemon(true);
        t.start();
    }

    private static String resolveAppLabel(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return "";
        try {
            PackageManager pm = ctx.getPackageManager();
            CharSequence cs = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
            return TvInputFieldSync.friendlyAppName(pkg, cs != null ? cs.toString() : "");
        } catch (Throwable ignored) {
            return TvInputFieldSync.friendlyAppName(pkg, "");
        }
    }
}
