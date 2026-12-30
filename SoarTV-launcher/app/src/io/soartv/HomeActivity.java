package io.soartv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.TextView;

/**
 * The SoarTV home screen (Android's "Home" role in SoarTV mode). It runs in the :home process: if it crashes,
 * the safety net in the main process keeps working. On the 3rd crash within 5 min, the Watchdog gives the home screen
 * back to the TV's original one.
 */
public class HomeActivity extends Activity {
    /** Opens All Apps (a remote's All Apps button, RemoteKeys). */
    static final String EXTRA_ALL_APPS = "io.soartv.ALL_APPS";
    /** Opens HDMI / Console inputs on TVs whose stock input overlay is disabled in SoarTV mode (e.g. Hisense). */
    static final String EXTRA_INPUTS = "io.soartv.INPUTS";
    /** Opens the dedicated Home screen directly (e.g. from Companion Remote while in an external video app). */
    public static final String EXTRA_OPEN_HOME = "io.soartv.OPEN_HOME";
    /** Opens the dedicated Apps tab directly (e.g. from Companion Remote while in an external app). */
    public static final String EXTRA_OPEN_APPS = "io.soartv.OPEN_APPS";
    /** Opens the dedicated Gaming screen directly (e.g. when exiting an active PC game stream). */
    public static final String EXTRA_OPEN_GAMING = "io.soartv.OPEN_GAMING";
    /** Returns focus cleanly to the Phone Mirroring Top-Bar tab when exiting {@link PhoneMirrorActivity}. */
    public static final String EXTRA_OPEN_MIRROR = "io.soartv.OPEN_MIRROR";
    /** Opens the dedicated Smart Home tab directly (e.g. from Companion Remote while in an external app). */
    public static final String EXTRA_OPEN_SMARTHOME = "io.soartv.OPEN_SMARTHOME";
    /** Opens SoarTV's dedicated Settings tab directly (e.g. from the TV remote's Settings button). */
    public static final String EXTRA_OPEN_SETTINGS = "io.soartv.OPEN_SETTINGS";
    /** Opens SoarTV's dedicated Search tab directly. */
    public static final String EXTRA_OPEN_SEARCH = "io.soartv.OPEN_SEARCH";
    /** Retains exact navigation state across Activity recreations (e.g. language change or system restart). */
    private static volatile HomeInputRouter.NavigationSnapshot retainedNavSnapshot;

    private HomeView home;
    private DreamView dreamView;
    private long dreamStartedAt;
    private int prefsVersion = Prefs.version;
    private String appliedLanguage;
    private String appliedCity;
    /** Delay after first UI frame before kicking off non-visual background boot syncs (Cloud, Location, Screensaver). */
    static final long DEFERRED_BOOT_SYNC_DELAY_MS = 500L;

    private final HomePerformanceEngine.RamLifecycleController ramLifecycle =
            new HomePerformanceEngine.RamLifecycleController();
    private final android.os.Handler lifecycleHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable pendingDeepShedRunnable;
    private Runnable deferredBootSyncRunnable;

    /**
     * Returns {@code true} only when a preference change requires full {@link Activity#recreate()}
     * (i.e. display language changed). Routine preference bumps (Trakt/Stremio sync, theme, genres,
     * gaming, screensaver) refresh in-place so returning from Native Settings never loses navigation state.
     */
    static boolean shouldRecreateForLanguageChange(String prevLanguage, String currentLanguage) {
        String a = prevLanguage == null ? "" : prevLanguage;
        String b = currentLanguage == null ? "" : currentLanguage;
        return !a.equals(b);
    }

    private static final String STATE_ACTIVE_SCREEN = "nav_active_screen";
    private static final String STATE_TOP_INDEX = "nav_top_index";
    private static final String STATE_ZONE = "nav_zone";
    private static final String STATE_SUB_TAB = "nav_sub_tab";
    private static final String STATE_HOME_ROW = "nav_home_row";
    private static final String STATE_HOME_COL = "nav_home_col";
    private static final String STATE_GRID_INDEX = "nav_grid_index";
    private static final String STATE_SETTINGS_PATH = "nav_settings_path";
    private static final String STATE_SETTINGS_DEPTHS = "nav_settings_depths";
    private static final String STATE_SETTINGS_FOCUS_RIGHT = "nav_settings_focus_right";
    private static final String STATE_SETTINGS_RIGHT_INDEX = "nav_settings_right_index";

    private static HomeInputRouter.NavigationSnapshot readSnapshotFromBundle(Bundle b) {
        if (b == null || !b.containsKey(STATE_ACTIVE_SCREEN)) return null;
        java.util.ArrayList<String> path = b.getStringArrayList(STATE_SETTINGS_PATH);
        int[] depths = b.getIntArray(STATE_SETTINGS_DEPTHS);
        return new HomeInputRouter.NavigationSnapshot(
                b.getInt(STATE_ACTIVE_SCREEN, HomeView.SCREEN_HOME),
                b.getInt(STATE_TOP_INDEX, HomeView.SCREEN_HOME),
                b.getInt(STATE_ZONE, 0),
                b.getInt(STATE_SUB_TAB, 0),
                b.getInt(STATE_HOME_ROW, 0),
                b.getInt(STATE_HOME_COL, 0),
                b.getInt(STATE_GRID_INDEX, 0),
                path,
                depths,
                b.getBoolean(STATE_SETTINGS_FOCUS_RIGHT, false),
                b.getInt(STATE_SETTINGS_RIGHT_INDEX, 0),
                null);
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (home != null && outState != null) {
            HomeInputRouter.NavigationSnapshot snap = home.captureNavigationSnapshot();
            retainedNavSnapshot = snap;
            outState.putInt(STATE_ACTIVE_SCREEN, snap.activeScreen);
            outState.putInt(STATE_TOP_INDEX, snap.topIndex);
            outState.putInt(STATE_ZONE, snap.zone);
            outState.putInt(STATE_SUB_TAB, snap.subTab);
            outState.putInt(STATE_HOME_ROW, snap.homeRow);
            outState.putInt(STATE_HOME_COL, snap.homeCol);
            outState.putInt(STATE_GRID_INDEX, snap.gridIndex);
            outState.putStringArrayList(STATE_SETTINGS_PATH, new java.util.ArrayList<>(snap.settingsPathIds));
            outState.putIntArray(STATE_SETTINGS_DEPTHS, snap.settingsDepthIndices);
            outState.putBoolean(STATE_SETTINGS_FOCUS_RIGHT, snap.settingsFocusRight);
            outState.putInt(STATE_SETTINGS_RIGHT_INDEX, snap.settingsRightIndex);
        }
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.request4kDisplayMode(getWindow());
        Backdrop.updateDisplaySize(this, 0, 0);
        Watchdog.install(this);
        SleepTimer.listen(this);
        SleepTimer.check(this);
        if (Watchdog.crashedTooOften(this)) {
            org.json.JSONObject s = HomeMode.state(this);
            if (!HomeMode.FREE.equals(s.optString("mode")) || s.optBoolean("homeReverted")) {
                // Already reverted to the stock launcher: clear the crash counter so opening SoarTV works immediately
                Watchdog.clear(this);
            } else {
                HomeMode.requestRevertHome(this);
                Watchdog.clear(this);
                TextView t = new TextView(this);
                t.setText(Ui.tr("SoarTV's home screen ran into a problem.\nGoing back to the TV's original home screen…\n\n(Press OK or Back to reopen SoarTV)"));
                t.setTextColor(Color.WHITE);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
                t.setGravity(Gravity.CENTER);
                t.setBackgroundColor(Color.rgb(7, 11, 30));
                t.setFocusable(true);
                t.setOnClickListener(v -> {
                    Watchdog.clear(this);
                    recreate();
                });
                setContentView(t);
                return;
            }
        }
        Ui.init(this);
        appliedLanguage = Prefs.language();
        appliedCity = Prefs.city();
        prefsVersion = Prefs.version;
        home = new HomeView(this);
        setContentView(home);
        // Defer non-visual boot syncs until after Frame #1 so Android gives 100% CPU & flash I/O to painting Home first
        deferredBootSyncRunnable = () -> {
            if (isFinishing() || isDestroyed()) return;
            UserProfileManager.get(this).syncWithCloudAsync(null);
            ScreensaverCatalog.prefetchAsync(this);
            CloudSyncManager.get(this).syncNowAsync("boot", null);
            if (Prefs.autoLocation()) {
                TvLocationService.get(this).refreshIfStaleAsync(false, null);
            }
        };
        home.post(() -> {
            if (deferredBootSyncRunnable != null && !isFinishing() && !isDestroyed()) {
                lifecycleHandler.postDelayed(deferredBootSyncRunnable, DEFERRED_BOOT_SYNC_DELAY_MS);
            }
        });
        getWindow().setBackgroundDrawable(null);
        if (getIntent().getBooleanExtra(EXTRA_OPEN_HOME, false)) {
            retainedNavSnapshot = null;
            home.showHomeScreen();
        } else if (getIntent().getBooleanExtra(EXTRA_OPEN_APPS, false)) {
            retainedNavSnapshot = null;
            home.showAppsScreen();
        } else if (getIntent().getBooleanExtra(EXTRA_ALL_APPS, false)) {
            retainedNavSnapshot = null;
            home.showAllApps();
        } else if (getIntent().getBooleanExtra(EXTRA_OPEN_GAMING, false)
                || getIntent().getBooleanExtra(EXTRA_INPUTS, false)) {
            retainedNavSnapshot = null;
            home.showGamingScreen();
        } else if (getIntent().getBooleanExtra(EXTRA_OPEN_MIRROR, false)) {
            retainedNavSnapshot = null;
            home.showMirrorScreen();
        } else if (getIntent().getBooleanExtra(EXTRA_OPEN_SMARTHOME, false)) {
            retainedNavSnapshot = null;
            home.showSmartHomeScreen();
        } else if (getIntent().getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) {
            retainedNavSnapshot = null;
            home.showSettingsScreen();
        } else if (getIntent().getBooleanExtra(EXTRA_OPEN_SEARCH, false)) {
            retainedNavSnapshot = null;
            home.showSearchScreen();
        } else if (retainedNavSnapshot != null) {
            home.restoreNavigationSnapshot(retainedNavSnapshot);
            retainedNavSnapshot = null;
        } else {
            HomeInputRouter.NavigationSnapshot fromBundle = readSnapshotFromBundle(savedInstanceState);
            if (fromBundle != null) {
                home.restoreNavigationSnapshot(fromBundle);
            }
        }
        // At power-on "Live TV" (#346): the first time the home screen comes up after a full start, in SoarTV mode.
        if (HomeMode.noteHomeShown(this) && SystemClock.elapsedRealtime() < 240_000 && "live".equals(Prefs.powerOn())) {
            org.json.JSONObject s = HomeMode.state(this);
            if (HomeMode.FREE.equals(s.optString("mode")) && !s.optBoolean("homeReverted")) home.postDelayed(powerOnLive, 10_000);
        }
    }

    private boolean resumed, keyPressed;

    /** Live TV, unless a key came first or something else is in front by then. */
    private final Runnable powerOnLive = () -> {
        if (!resumed || keyPressed) return;
        AppLog.w("at power-on: Live TV");
        HomeApps.open(this, HomeApps.action(HomeApps.LIVE_TV, HomeApps.TOP_LIVE, Ui.tr("Live TV"), "live_tv"), null);
    };

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (pendingDeepShedRunnable != null) {
            lifecycleHandler.removeCallbacks(pendingDeepShedRunnable);
            pendingDeepShedRunnable = null;
        }
        ramLifecycle.onResume();
        // TCL's Android 11 records the home activity as translucent (occludesParent=false) whatever its theme says:
        // Android then keeps the app just left visible, and home tasks are layered under all others, so that app stays
        // on screen over ours. Opaque again on every resume (setTranslucent is public from Android 11).
        if (TvDeviceProfile.current().requiresOpaqueResumeFix()) setTranslucent(false);
        if (prefsVersion != Prefs.version) {
            prefsVersion = Prefs.version;
            String curCity = Prefs.city();
            if (appliedCity == null || !appliedCity.equals(curCity)) {
                appliedCity = curCity;
                HomeData.get(this).settingsChanged();
            }
            String curLang = Prefs.language();
            if (shouldRecreateForLanguageChange(appliedLanguage, curLang)) {
                appliedLanguage = curLang;
                if (home != null) {
                    retainedNavSnapshot = home.captureNavigationSnapshot();
                }
                recreate();
                return;
            }
        }
        if (home != null) home.resume();
        CloudSyncManager.get(this).onHomeResumed();
        if (Prefs.autoLocation()) {
            TvLocationService.get(this).refreshIfStaleAsync(false, null);
        }
        Updates.tellOnce(this);   // an update the week's check got ready: said once
        GamingZone.handleLauncherResume(this);
    }

    @Override protected void onPause() {
        resumed = false;
        CloudSyncManager.get(this).onHomePaused();
        stopScreensaverNow(false);
        if (home != null) {
            retainedNavSnapshot = home.captureNavigationSnapshot();
            home.pause();
        }
        super.onPause();
    }

    @Override protected void onStop() {
        super.onStop();
        // Phase 2 (BACKGROUND_WARM — Methods 1A + 3B): immediately shed all off-screen 4K hero backdrops
        // (freeing 100-300 MB for Stremio/Netflix) while keeping Continue Watching + top visible posters +
        // the #1 full native 4K focused hero + App tiles in RAM for 0ms return with zero blurry-to-sharp jumps.
        Recs.setBackgroundActivityPaused(true);
        final long shedGen = ramLifecycle.onStopToWarm(SystemClock.uptimeMillis());
        if (home != null) {
            home.enterBackgroundWarm();
        } else {
            Recs.get(this).trim();
        }
        GamingZone.trimMemoryForStreaming();
        // Schedule Phase 3 (BACKGROUND_DEEP_SHED) after 3 minutes in background so long movies leave :home tiny.
        if (pendingDeepShedRunnable != null) {
            lifecycleHandler.removeCallbacks(pendingDeepShedRunnable);
        }
        pendingDeepShedRunnable = () -> {
            pendingDeepShedRunnable = null;
            if (ramLifecycle.tryEscalateDelayedDeepShed(shedGen)) {
                executeDeepShed();
            }
        };
        lifecycleHandler.postDelayed(pendingDeepShedRunnable, HomePerformanceEngine.DEEP_SHED_DELAY_MS);
    }

    private void executeDeepShed() {
        Recs.setBackgroundActivityPaused(true);
        if (home != null) {
            home.enterBackgroundDeepShed();
        } else {
            Recs.get(this).trimDeepForStreamingOrCritical();
            HomeApps.trimTilesForDeepShed();
        }
        GamingZone.trimMemoryForStreaming();
    }

    /**
     * Immediately starts the 4K UHD photography screensaver directly inside {@link HomeActivity}.
     * Pressing any remote navigation, OK, or Back key exits cleanly back to the exact Settings node.
     */
    void startScreensaverNow() {
        if (dreamView != null) return;
        if (home != null) home.pause();
        dreamView = new DreamView(this);
        dreamStartedAt = SystemClock.uptimeMillis();
        setContentView(dreamView);
        dreamView.start();
    }

    /**
     * Stops the active in-activity screensaver and restores {@link HomeView}.
     */
    void stopScreensaverNow(boolean resumeHome) {
        if (dreamView == null) return;
        dreamView.stop();
        dreamView = null;
        if (home != null) {
            setContentView(home);
            if (resumeHome && resumed) home.resume();
        }
    }

    /** Opens SoarTV's Settings tab directly when invoked by the remote Settings button while already in HomeActivity. */
    void openSettingsTabFromRemote() {
        stopScreensaverNow(true);
        if (home != null) {
            home.showSettingsScreen();
        }
    }

    /** Home button pressed on the home screen: back to the entry state (focus on the first app, sheet closed). */
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        stopScreensaverNow(true);
        if (home == null) return;
        if (intent.getBooleanExtra(EXTRA_OPEN_HOME, false)) {
            retainedNavSnapshot = null;
            home.showHomeScreen();
            return;
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_APPS, false)) {
            retainedNavSnapshot = null;
            home.showAppsScreen();
            return;
        }
        if (intent.getBooleanExtra(EXTRA_ALL_APPS, false)) {
            home.showAllApps();
            return;
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_GAMING, false)
                || intent.getBooleanExtra(EXTRA_INPUTS, false)) {
            home.showGamingScreen();
            return;
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_MIRROR, false)) {
            home.showMirrorScreen();
            return;
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_SMARTHOME, false)) {
            retainedNavSnapshot = null;
            home.showSmartHomeScreen();
            return;
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) {
            home.showSettingsScreen();
            return;
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_SEARCH, false)) {
            retainedNavSnapshot = null;
            home.showSearchScreen();
            return;
        }
        retainedNavSnapshot = null;
        long now = SystemClock.uptimeMillis();
        boolean twice = Prefs.recents().equals("home") && lastHome != 0 && now - lastHome < TWICE_MS;
        lastHome = twice ? 0 : now;
        if (twice) home.showRecents();
        else home.reset(true);
    }

    /** When Home was last pressed, and how soon the second press counts (Settings > Home Settings). */
    private long lastHome;
    private static final long TWICE_MS = 700;

    @Override protected void onDestroy() {
        if (deferredBootSyncRunnable != null) {
            lifecycleHandler.removeCallbacks(deferredBootSyncRunnable);
            deferredBootSyncRunnable = null;
        }
        if (pendingDeepShedRunnable != null) {
            lifecycleHandler.removeCallbacks(pendingDeepShedRunnable);
            pendingDeepShedRunnable = null;
        }
        stopScreensaverNow(false);
        if (home != null) {
            home.removeCallbacks(powerOnLive);
            home.destroy();
        }
        super.onDestroy();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // Only escalate to Phase-3 deep shed on genuine OS memory pressure (CRITICAL / MODERATE / COMPLETE),
        // NOT routine TRIM_MEMORY_UI_HIDDEN which is already handled by Phase-2 BACKGROUND_WARM in onStop().
        if (HomePerformanceEngine.shouldShedDeepForTrimLevel(level)) {
            if (pendingDeepShedRunnable != null) {
                lifecycleHandler.removeCallbacks(pendingDeepShedRunnable);
                pendingDeepShedRunnable = null;
            }
            if (ramLifecycle.forceDeepShed()) {
                executeDeepShed();
            }
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        keyPressed = true;
        if (dreamView != null) {
            // Ignore the trailing ACTION_UP from the OK press that launched "Start Screensaver"
            if (SystemClock.uptimeMillis() - dreamStartedAt < 400 && event.getAction() == KeyEvent.ACTION_UP) {
                return true;
            }
            if (dreamView.handleKeyEvent(event)) return true;
            int code = event.getKeyCode();
            boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
            boolean backOrHome = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE || code == KeyEvent.KEYCODE_HOME;
            if (ok || backOrHome) {
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    stopScreensaverNow(true);
                }
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (RemoteKeys.onKey(this, event)) return true;
        if (home != null && home.onKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == TvLocationService.REQ_CODE_LOCATION && home != null) {
            boolean granted = TvLocationService.hasLocationPermission(this);
            if (!granted && grantResults != null) {
                for (int r : grantResults) {
                    if (r == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        granted = true;
                        break;
                    }
                }
            }
            home.onLocationPermissionResult(granted);
        }
    }

    @Override public boolean dispatchGenericMotionEvent(android.view.MotionEvent event) {
        if (home != null && home.onGamepadMotion(event)) return true;
        return super.dispatchGenericMotionEvent(event);
    }

}
