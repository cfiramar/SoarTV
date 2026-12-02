package io.soartv;

import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java + Android TV bridge powering two Companion Remote capabilities with zero PC dependency:
 * <ol>
 *   <li><b>Mirrored Interactive TV Modals ({@link ActiveModal})</b>: Serializes active TV dialogs
 *       (Trakt/Stremio QR links, pairing approval, Liquid Glass choices, Hold-OK menus, Sleep Timer,
 *       Game Launch, Sync modals) onto {@code /api/status} so the phone Companion Remote automatically
 *       pops up a matching one-tap sheet (opening QR links directly in the phone browser without a camera).</li>
 *   <li><b>Reliable TV Wake-Up</b>: Immediately dismisses any active screensaver across processes,
 *       pulses an {@code ACQUIRE_CAUSES_WAKEUP | ON_AFTER_RELEASE} wake lock to light up the screen and
 *       reset Android's idle timer, and falls back to Zero-PC loopback ADB {@code KEYCODE_WAKEUP (224)}
 *       whenever the display is non-interactive or dreaming.</li>
 * </ol>
 */
public final class TvRemoteBridge {

    public static final String ACTION_DISMISS_SCREENSAVER = "io.soartv.ACTION_DISMISS_SCREENSAVER";
    public static final String ACTION_REMOTE_LOCK_SCREEN = "io.soartv.ACTION_REMOTE_LOCK_SCREEN";
    public static final String SCREENSAVER_FLAG_FILE = "screensaver_active.flag";
    public static final String KIND_QR_LINK = "qr_link";
    public static final String KIND_ACTIONS = "actions";

    private static final long WAKE_LOCK_COOLDOWN_MS = 1_200L;
    private static final long ADB_WAKE_COOLDOWN_MS = 2_000L;
    private static final long WAKE_LOCK_HOLD_MS = 1_500L;
    private static final long SCREENSAVER_FLAG_MAX_AGE_MS = 14_400_000L; // 4 hours safety ceiling

    private static volatile long lastWakeLockMs = 0L;
    private static volatile long lastAdbWakeMs = 0L;

    private TvRemoteBridge() {}

    /** Single clickable action mirrored to the Companion Remote modal sheet. */
    public static final class ModalAction {
        public final String id;
        public final String label;
        public final String style; // "primary", "blue", "secondary", "danger"

        public ModalAction(String id, String label, String style) {
            this.id = id != null ? id.trim() : "";
            this.label = label != null ? label.trim() : "";
            this.style = (style != null && !style.trim().isEmpty()) ? style.trim() : "secondary";
        }
    }

    /** Immutable snapshot of an active user-action TV modal mirrored to the Companion Remote. */
    public static final class ActiveModal {
        public static final ActiveModal INACTIVE = new ActiveModal(
                false, "", "", "", "", "", "", "", Collections.emptyList(), false);

        public final boolean active;
        public final String id;
        public final String kind;
        public final String title;
        public final String subtitle;
        public final String url;
        public final String code;
        public final String primaryUrlLabel;
        public final List<ModalAction> actions;
        public final boolean adminOnly;

        public ActiveModal(
                boolean active,
                String id,
                String kind,
                String title,
                String subtitle,
                String url,
                String code,
                String primaryUrlLabel,
                List<ModalAction> actions,
                boolean adminOnly) {
            this.active = active;
            this.id = id != null ? id : "";
            this.kind = kind != null ? kind : KIND_ACTIONS;
            this.title = title != null ? title : "";
            this.subtitle = subtitle != null ? subtitle : "";
            this.url = isSafeExternalModalUrl(url) ? url.trim() : "";
            this.code = code != null ? code.trim() : "";
            this.primaryUrlLabel = primaryUrlLabel != null ? primaryUrlLabel.trim() : "";
            this.actions = actions != null
                    ? Collections.unmodifiableList(new ArrayList<>(actions))
                    : Collections.emptyList();
            this.adminOnly = adminOnly;
        }

        /** Converts this modal snapshot to JSON for {@code /api/status}, hiding admin-only modals from non-admins. */
        public JSONObject toJsonForRole(RemoteAuthManager.Role role) throws JSONException {
            JSONObject obj = new JSONObject();
            if (!active || (adminOnly && role != RemoteAuthManager.Role.ADMIN)) {
                obj.put("active", false);
                return obj;
            }
            obj.put("active", true);
            obj.put("id", id);
            obj.put("kind", kind);
            obj.put("title", title);
            obj.put("subtitle", subtitle);
            obj.put("url", url);
            obj.put("code", code);
            obj.put("primaryUrlLabel", primaryUrlLabel);
            JSONArray arr = new JSONArray();
            for (ModalAction act : actions) {
                if (act == null || act.id.isEmpty() || act.label.isEmpty()) continue;
                JSONObject ao = new JSONObject();
                ao.put("id", act.id);
                ao.put("label", act.label);
                ao.put("style", act.style);
                arr.put(ao);
            }
            obj.put("actions", arr);
            return obj;
        }
    }

    /**
     * Strictly allows {@code https://} URLs for mirrored QR browser links (rejecting {@code javascript:},
     * {@code file:}, {@code intent:}, and blank values).
     */
    public static boolean isSafeExternalModalUrl(String rawUrl) {
        if (rawUrl == null) return false;
        String trimmed = rawUrl.trim();
        if (trimmed.length() < 12 || trimmed.length() > 512) return false;
        String lower = trimmed.toLowerCase(Locale.US);
        return lower.startsWith("https://") && !lower.contains(" ") && !lower.contains("\n") && !lower.contains("\r");
    }

    /**
     * Pure decision helper determining whether loopback ADB {@code KEYCODE_WAKEUP (224)} should fire.
     * Avoids redundant ADB calls when the TV is already awake and not dreaming, and enforces cooldown.
     */
    public static boolean shouldDispatchAdbWake(
            boolean isInteractive,
            boolean screensaverActive,
            boolean forceWakeRequest,
            long lastAdbWakeAtMs,
            long nowMs) {
        if (nowMs - lastAdbWakeAtMs < ADB_WAKE_COOLDOWN_MS) {
            return false;
        }
        return !isInteractive || screensaverActive || (forceWakeRequest && !isInteractive);
    }

    /** Records whether the TV screensaver is currently active so {@code :home} can detect it across processes. */
    public static void markScreensaverActive(Context context, boolean active) {
        if (context == null) return;
        try {
            File flag = new File(context.getFilesDir(), SCREENSAVER_FLAG_FILE);
            if (active) {
                try (FileOutputStream fos = new FileOutputStream(flag, false)) {
                    fos.write(String.valueOf(System.currentTimeMillis()).getBytes(StandardCharsets.UTF_8));
                }
            } else if (flag.exists()) {
                //noinspection ResultOfMethodCallIgnored
                flag.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    /** Returns {@code true} when {@link Screensaver} reported an active dream session recently. */
    public static boolean isScreensaverActive(Context context) {
        if (context == null) return false;
        try {
            File flag = new File(context.getFilesDir(), SCREENSAVER_FLAG_FILE);
            if (!flag.exists()) return false;
            long age = System.currentTimeMillis() - flag.lastModified();
            if (age < 0L || age > SCREENSAVER_FLAG_MAX_AGE_MS) {
                //noinspection ResultOfMethodCallIgnored
                flag.delete();
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Wakes the TV display, dismisses any running screensaver, and resets Android's idle timer whenever
     * the user interacts with the Companion Remote App. Safe to call from any thread.
     */
    @SuppressWarnings("deprecation")
    public static void wakeTvFromRemote(Context context, boolean explicitWakeCall) {
        if (context == null) return;
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final long now = System.currentTimeMillis();
        final boolean dreaming = isScreensaverActive(app);

        // 1. Immediately dismiss our own Screensaver across processes if running
        if (dreaming || explicitWakeCall) {
            try {
                Intent dismiss = new Intent(ACTION_DISMISS_SCREENSAVER);
                dismiss.setPackage(app.getPackageName());
                app.sendBroadcast(dismiss);
            } catch (Throwable ignored) {
            }
        }

        // 2. Pulse SCREEN_BRIGHT_WAKE_LOCK | ACQUIRE_CAUSES_WAKEUP | ON_AFTER_RELEASE to wake panel & reset idle timeout
        boolean interactive = true;
        try {
            PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                interactive = pm.isInteractive();
                if (!interactive || dreaming || (now - lastWakeLockMs >= WAKE_LOCK_COOLDOWN_MS)) {
                    lastWakeLockMs = now;
                    PowerManager.WakeLock wl = pm.newWakeLock(
                            PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                                    | PowerManager.ACQUIRE_CAUSES_WAKEUP
                                    | PowerManager.ON_AFTER_RELEASE,
                            "soartv:remote_wake");
                    wl.setReferenceCounted(false);
                    wl.acquire(WAKE_LOCK_HOLD_MS);
                    try {
                        wl.release();
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 3. When display is non-interactive or dreaming, send KEYCODE_WAKEUP (224) via Zero-PC loopback ADB
        if (shouldDispatchAdbWake(interactive, dreaming, explicitWakeCall, lastAdbWakeMs, now)) {
            lastAdbWakeMs = now;
            Thread t = new Thread(() -> {
                try (Adb adb = Adb.connectSignedOnly(app)) {
                    if (adb != null) {
                        adb.shell("input keyevent 224");
                        // Some TV firmware ignores KEYCODE_WAKEUP in deeper standby; send KEYCODE_POWER only if still asleep
                        try {
                            PowerManager pmCheck = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
                            if (pmCheck != null && !pmCheck.isInteractive()) {
                                Thread.sleep(180L);
                                if (!pmCheck.isInteractive()) {
                                    adb.shell("input keyevent 26");
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }, "soartv-remote-wake");
            t.setDaemon(true);
            t.start();
        }
    }

    /** Returns whether the TV screen is currently interactive (awake). Defaults to {@code true} on stub/null contexts. */
    public static boolean isTvScreenOn(Context context) {
        if (context == null) return true;
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    /**
     * Resolves a power control action ({@code "on"}, {@code "off"}, or {@code "toggle"}) into the concrete target
     * action ({@code "on"} or {@code "off"}) given current display interactivity. Pure helper for headless JVM tests.
     */
    public static String resolvePowerAction(String requestedAction, boolean screenCurrentlyOn) {
        String clean = requestedAction == null ? "" : requestedAction.trim().toLowerCase(Locale.US);
        if ("on".equals(clean) || "wake".equals(clean) || "wakeup".equals(clean)) {
            return "on";
        }
        if ("off".equals(clean) || "sleep".equals(clean) || "standby".equals(clean)) {
            return "off";
        }
        return screenCurrentlyOn ? "off" : "on";
    }

    /** Result of a remote TV power command ({@code POST /api/power}). */
    public static final class PowerResult {
        public final boolean ok;
        public final String action;
        public final boolean screenOn;
        public final String method;

        public PowerResult(boolean ok, String action, boolean screenOn, String method) {
            this.ok = ok;
            this.action = action != null ? action : "";
            this.screenOn = screenOn;
            this.method = method != null ? method : "";
        }
    }

    /**
     * Puts the TV into standby/sleep mode using Zero-PC loopback ADB ({@code KEYCODE_SLEEP = 223}),
     * falling back to {@link RemoteKeyService}'s {@code GLOBAL_ACTION_LOCK_SCREEN} broadcast when ADB is unavailable.
     */
    public static PowerResult sleepTvFromRemote(Context context) {
        if (context == null) return new PowerResult(false, "off", true, "no_context");
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        boolean adbSent = false;
        try (Adb adb = Adb.connectSignedOnly(app)) {
            if (adb != null) {
                adb.shell("input keyevent KEYCODE_SLEEP");
                adbSent = true;
            }
        } catch (Throwable ignored) {
        }
        if (!adbSent) {
            try {
                Intent lockIntent = new Intent(ACTION_REMOTE_LOCK_SCREEN);
                lockIntent.setPackage(app.getPackageName());
                app.sendBroadcast(lockIntent);
            } catch (Throwable ignored) {
            }
        }
        return new PowerResult(true, "off", false, adbSent ? "adb_sleep" : "accessibility_lock");
    }

    /**
     * Executes a remote power command ({@code "on"}, {@code "off"}, or {@code "toggle"}) directly on the TV.
     */
    public static PowerResult setTvPowerFromRemote(Context context, String requestedAction) {
        boolean currentlyOn = isTvScreenOn(context);
        String resolved = resolvePowerAction(requestedAction, currentlyOn);
        if ("off".equals(resolved)) {
            return sleepTvFromRemote(context);
        }
        wakeTvFromRemote(context, true);
        return new PowerResult(true, "on", true, "wake_bridge");
    }

    /**
     * Normalizes a 6-byte hardware MAC address to lowercase colon-separated form ({@code "aa:bb:cc:dd:ee:ff"}),
     * rejecting placeholder/invalid values such as {@code "02:00:00:00:00:00"} or {@code "00:00:00:00:00:00"}.
     */
    public static String normalizeMacAddress(String raw) {
        if (raw == null) return "";
        String hex = raw.trim().replaceAll("[^0-9A-Fa-f]", "").toLowerCase(Locale.US);
        if (hex.length() != 12) return "";
        if ("000000000000".equals(hex) || "020000000000".equals(hex) || "ffffffffffff".equals(hex)) {
            return "";
        }
        StringBuilder sb = new StringBuilder(17);
        for (int i = 0; i < 12; i += 2) {
            if (i > 0) sb.append(':');
            sb.append(hex.charAt(i)).append(hex.charAt(i + 1));
        }
        return sb.toString();
    }

    /**
     * Extracts a non-placeholder TV device MAC address from Android 14 {@code dumpsys wifi} /
     * {@code dumpsys ethernet}, {@code ip link show}, or sysfs output while strictly ignoring router
     * {@code BSSID:} addresses and broadcast {@code brd} addresses.
     */
    public static String parseMacFromCommandOutput(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String macRe = "([0-9A-Fa-f]{2}(?:[:\\-][0-9A-Fa-f]{2}){5})";
        // 1. Prefer an active up Ethernet interface MAC (best hardware support for Wake-on-LAN)
        java.util.regex.Matcher ethUp = java.util.regex.Pattern
                .compile("up:\\s*true[^\\n]*hwAddress:\\s*" + macRe, java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(raw);
        if (ethUp.find()) {
            String clean = normalizeMacAddress(ethUp.group(1));
            if (!clean.isEmpty()) return clean;
        }
        // 2. Active Wi-Fi station MAC from `dumpsys wifi` (`MAC: xx:xx:...`, never `BSSID:`)
        java.util.regex.Matcher wifiMac = java.util.regex.Pattern
                .compile("\\bMAC:\\s*" + macRe)
                .matcher(raw);
        while (wifiMac.find()) {
            String clean = normalizeMacAddress(wifiMac.group(1));
            if (!clean.isEmpty()) return clean;
        }
        // 3. `link/ether <mac>` from `ip link show` or Ethernet `hwAddress: <mac>`
        java.util.regex.Matcher labeled = java.util.regex.Pattern
                .compile("(?:link/ether|hwAddress:)\\s*" + macRe, java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(raw);
        while (labeled.find()) {
            String clean = normalizeMacAddress(labeled.group(1));
            if (!clean.isEmpty()) return clean;
        }
        // 4. Plain sysfs output (skip lines containing router BSSID)
        for (String line : raw.split("\\r?\\n")) {
            if (line.contains("BSSID:")) continue;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(macRe).matcher(line);
            while (m.find()) {
                String clean = normalizeMacAddress(m.group(1));
                if (!clean.isEmpty()) return clean;
            }
        }
        return "";
    }
}
