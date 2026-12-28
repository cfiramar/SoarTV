package io.soartv;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.view.InputDevice;
import android.view.KeyEvent;

import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Remaps the three under-D-pad buttons on MECOOL G10 physical remotes one position to the right
 * when enabled per-TV in {@link Prefs#mecoolShiftUnderDpad()}.
 *
 * <p><b>Why:</b> MECOOL G10 remotes place {@code Back | Home | Live TV} below the D-pad, whereas
 * Xiaomi and several other TV remotes place {@code Back} in the middle and {@code Home} on the right.
 * Shifting the row one step right gives consistent muscle memory across TVs in the same household
 * without affecting virtual remotes, the phone Companion Remote, or game controllers.
 *
 * <p><b>What:</b> Intercepts physical MECOOL G10 keys inside {@link RemoteKeyService#onKeyEvent(KeyEvent)}:
 * <ul>
 *   <li>Left ({@link KeyEvent#KEYCODE_BACK}) &rarr; {@link Action#SOURCE} ({@code KEYCODE_TV_INPUT} / inputs)</li>
 *   <li>Middle ({@link KeyEvent#KEYCODE_HOME}) &rarr; {@link Action#BACK} ({@code GLOBAL_ACTION_BACK})</li>
 *   <li>Right ({@link KeyEvent#KEYCODE_TV} / {@link KeyEvent#KEYCODE_GUIDE}) &rarr; {@link Action#HOME} (SoarTV Home)</li>
 * </ul>
 */
public final class MecoolRemoteRemap {

    /** USB/BT vendor and product IDs for the MECOOL Google Reference G10 remote ({@code Vendor_0957_Product_0007.kl}). */
    public static final int MECOOL_G10_VENDOR_ID = 0x0957;
    public static final int MECOOL_G10_PRODUCT_ID = 0x0007;
    /** Fallback Amlogic IR receiver IDs used when the G10 remote falls back to IR ({@code ir_keypad0_0}). */
    public static final int MECOOL_IR_VENDOR_ID = 0x0001;
    public static final int MECOOL_IR_PRODUCT_ID = 0x0001;

    /** Android KeyEvent numeric constants kept explicit for minSdk / headless JVM clarity. */
    public static final int KEYCODE_TV = 170;
    public static final int KEYCODE_GUIDE = 172;
    public static final int KEYCODE_TV_INPUT = 178;

    private static final String ACTION_VIEW_INPUTS = "com.android.tv.action.VIEW_INPUTS";
    private static final long ADB_IDLE_CLOSE_MS = 30_000L;

    /** Remapped logical action produced for an intercepted MECOOL physical remote key. */
    public enum Action {
        NONE,
        SOURCE,
        BACK,
        HOME
    }

    private final ScheduledExecutorService sourceExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "soartv-mecool-remap");
        t.setDaemon(true);
        return t;
    });
    private Adb persistentAdb;
    private ScheduledFuture<?> adbIdleCloseTask;

    /** Returns {@code true} if the given device build strings identify MECOOL hardware. */
    public static boolean isMecoolHardware(String manufacturer, String brand, String model) {
        return TvDeviceProfile.detectBrand(manufacturer, brand, model) == TvDeviceProfile.Brand.MECOOL;
    }

    /** Returns {@code true} when running on MECOOL Android TV hardware. */
    public static boolean isCurrentDeviceMecool() {
        try {
            return isMecoolHardware(Build.MANUFACTURER, Build.BRAND, Build.MODEL);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Identifies whether a key event came from a physical MECOOL G10 remote (Bluetooth or MECOOL IR keypad).
     *
     * <p>Strictly excludes virtual/injected key events ({@code deviceId <= 0}), ADB {@code input keyevent},
     * Companion Remote, Google TV virtual remote, and physical game controllers so injected actions never
     * loop and secondary remotes keep standard behavior.
     */
    public static boolean isMecoolRemoteDevice(
            int deviceId,
            int vendorId,
            int productId,
            String deviceName,
            int source,
            boolean isMecoolHost) {
        if (deviceId <= 0) {
            return false;
        }
        if ((source & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) {
            return false;
        }
        if ((source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                && (source & InputDevice.SOURCE_KEYBOARD) != InputDevice.SOURCE_KEYBOARD) {
            return false;
        }
        if (vendorId == MECOOL_G10_VENDOR_ID && productId == MECOOL_G10_PRODUCT_ID) {
            return true;
        }
        String lower = deviceName == null ? "" : deviceName.trim().toLowerCase(Locale.ROOT);
        if (vendorId > 0 && lower.contains("remoteg10")) {
            return true;
        }
        return isMecoolHost
                && vendorId == MECOOL_IR_VENDOR_ID
                && productId == MECOOL_IR_PRODUCT_ID
                && lower.startsWith("ir_keypad");
    }

    /**
     * Pure keycode mapping for the shifted under-D-pad row:
     * {@code BACK -> SOURCE}, {@code HOME -> BACK}, {@code TV / GUIDE -> HOME}.
     */
    public static Action resolveAction(boolean remapEnabled, boolean isMecoolRemote, int keyCode) {
        if (!remapEnabled || !isMecoolRemote) {
            return Action.NONE;
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
                return Action.SOURCE;
            case KeyEvent.KEYCODE_HOME:
                return Action.BACK;
            case KEYCODE_TV:
            case KEYCODE_GUIDE:
                return Action.HOME;
            default:
                return Action.NONE;
        }
    }

    /**
     * Intercepts and executes shifted MECOOL under-D-pad actions inside {@link RemoteKeyService}.
     *
     * @return {@code true} when the key event was consumed (both {@code ACTION_DOWN} and {@code ACTION_UP}).
     */
    public boolean onKeyEvent(AccessibilityService service, KeyEvent event) {
        if (service == null || event == null || !Prefs.mecoolShiftUnderDpad()) {
            return false;
        }
        int devId = event.getDeviceId();
        if (devId <= 0) {
            return false;
        }
        InputDevice dev = InputDevice.getDevice(devId);
        if (dev == null) {
            return false;
        }
        boolean isRemote = isMecoolRemoteDevice(
                devId,
                dev.getVendorId(),
                dev.getProductId(),
                dev.getName(),
                event.getSource(),
                isCurrentDeviceMecool());
        Action action = resolveAction(true, isRemote, event.getKeyCode());
        if (action == Action.NONE) {
            return false;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            AppLog.w("mecool remap: key=" + event.getKeyCode()
                    + " scan=" + event.getScanCode()
                    + " dev=" + dev.getName()
                    + " -> " + action);
            executeAction(service, action);
        }
        // Consume DOWN, UP, and repeats so stock Back/Home/LiveTV never leaks to the foreground app or system policy.
        return true;
    }

    private void executeAction(AccessibilityService service, Action action) {
        switch (action) {
            case BACK:
                try {
                    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                } catch (Throwable ignored) {
                }
                break;
            case HOME:
                try {
                    Intent launchHome = new Intent(service, HomeActivity.class)
                            .putExtra(HomeActivity.EXTRA_OPEN_HOME, true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    service.startActivity(launchHome);
                } catch (Throwable ignored) {
                    try {
                        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
                    } catch (Throwable ignored2) {
                    }
                }
                break;
            case SOURCE:
                dispatchSource(service.getApplicationContext());
                break;
            default:
                break;
        }
    }

    private void dispatchSource(Context appContext) {
        if (appContext == null) return;
        try {
            Intent viewInputs = new Intent(ACTION_VIEW_INPUTS);
            if (appContext.getPackageManager().resolveActivity(viewInputs, 0) != null) {
                appContext.startActivity(viewInputs.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            sourceExecutor.execute(() -> {
                if (adbIdleCloseTask != null) {
                    adbIdleCloseTask.cancel(false);
                    adbIdleCloseTask = null;
                }
                for (int attempt = 0; attempt < 2; attempt++) {
                    try {
                        if (persistentAdb == null) {
                            persistentAdb = Adb.connectSignedOnly(appContext);
                        }
                        if (persistentAdb == null) {
                            AppLog.w("mecool remap: source unavailable (loopback ADB not connected)");
                            return;
                        }
                        persistentAdb.shell("input keyevent " + KEYCODE_TV_INPUT);
                        adbIdleCloseTask = sourceExecutor.schedule(
                                this::closePersistentAdbOnExecutor,
                                ADB_IDLE_CLOSE_MS,
                                TimeUnit.MILLISECONDS);
                        return;
                    } catch (Throwable ignored) {
                        closePersistentAdbOnExecutor();
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void closePersistentAdbOnExecutor() {
        if (adbIdleCloseTask != null) {
            adbIdleCloseTask.cancel(false);
            adbIdleCloseTask = null;
        }
        if (persistentAdb != null) {
            try {
                persistentAdb.close();
            } catch (Throwable ignored) {
            }
            persistentAdb = null;
        }
    }

    /** Releases any idle loopback ADB socket when {@link RemoteKeyService} is destroyed. */
    public void detach() {
        try {
            sourceExecutor.execute(this::closePersistentAdbOnExecutor);
        } catch (RejectedExecutionException ignored) {
        }
    }
}
