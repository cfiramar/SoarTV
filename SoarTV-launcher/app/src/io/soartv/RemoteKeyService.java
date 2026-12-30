package io.soartv;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.IBinder;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Sees the remote's keys before any app does, so the app buttons work from inside Netflix, Disney and the rest. The
 * system waits for it on every key (up to half a second), so it runs in a process of its own and does next to nothing.
 * Also assists BluetoothPairingDialog on Android 14 / Xiaomi TVs when dialog buttons lack initial D-pad focus, keeps
 * {@link RemoteHostService} ({@code :home}) alive for the phone Companion Remote, and executes BAL-exempt
 * Home/tab jumps and instant {@code GLOBAL_ACTION_BACK} while third-party streaming apps are in the foreground.
 */
public class RemoteKeyService extends AccessibilityService {
    public static final String ACTION_REMOTE_NAV_ACTION = "io.soartv.ACTION_REMOTE_NAV_ACTION";
    public static final String EXTRA_NAV_ACTION = "nav_action";
    public static final String EXTRA_HOME_SCREEN_KEY = "home_screen_extra";

    private final BluetoothPairingAssist pairingAssist = new BluetoothPairingAssist();
    private final MecoolRemoteRemap mecoolRemap = new MecoolRemoteRemap();
    private final TvInputFieldSync inputFieldSync = new TvInputFieldSync();
    private final TvContextTracker contextTracker = new TvContextTracker();
    private final StremioUiTracker stremioUiTracker = new StremioUiTracker();
    private final StremioSubtitleAssist subtitleAssist = new StremioSubtitleAssist();
    private BroadcastReceiver lockScreenReceiver;
    private BroadcastReceiver screenshotReceiver;
    private BroadcastReceiver remoteNavReceiver;
    private boolean remoteHostBound;
    private volatile android.os.IBinder remoteHostBinder;
    private final ServiceConnection remoteHostConn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            remoteHostBinder = service;
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            remoteHostBinder = null;
        }
    };

    /** Sends a zero-block FLAG_ONEWAY pre-warm hint to :home the millisecond physical Home is pressed (Method 3C). */
    private void notifyHomePrewarmOneWay() {
        IBinder b = remoteHostBinder;
        if (b == null || !b.isBinderAlive()) return;
        android.os.Parcel data = android.os.Parcel.obtain();
        try {
            b.transact(RemoteHostService.TRANSACTION_PREWARM_HOME, data, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable ignored) {
        } finally {
            data.recycle();
        }
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                int needed = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                        | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                        | AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
                if ((info.flags & needed) != needed) {
                    info.flags |= needed;
                    setServiceInfo(info);
                }
            }
        } catch (Throwable ignored) {
        }
        inputFieldSync.attach(this);
        stremioUiTracker.attach(this);
        subtitleAssist.attach(this);
        registerLockScreenReceiver();
        registerScreenshotReceiver();
        registerRemoteNavReceiver();
        bindRemoteHostKeepAlive();
    }

    private void bindRemoteHostKeepAlive() {
        if (remoteHostBound) return;
        try {
            Intent svc = new Intent(this, RemoteHostService.class);
            remoteHostBound = bindService(svc, remoteHostConn, Context.BIND_AUTO_CREATE | Context.BIND_NOT_FOREGROUND);
        } catch (Throwable ignored) {
            remoteHostBound = false;
        }
    }

    private void unbindRemoteHostKeepAlive() {
        if (!remoteHostBound) return;
        remoteHostBound = false;
        try {
            unbindService(remoteHostConn);
        } catch (Throwable ignored) {
        }
    }

    private void registerRemoteNavReceiver() {
        unregisterRemoteNavReceiver();
        remoteNavReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (intent == null || !ACTION_REMOTE_NAV_ACTION.equals(intent.getAction())) return;
                String navAction = intent.getStringExtra(EXTRA_NAV_ACTION);
                String screenExtra = intent.getStringExtra(EXTRA_HOME_SCREEN_KEY);
                if ("back".equals(navAction)) {
                    try {
                        performGlobalAction(GLOBAL_ACTION_BACK);
                    } catch (Throwable ignored) {
                    }
                    return;
                }
                if (screenExtra != null && !screenExtra.trim().isEmpty()) {
                    try {
                        Intent launchHome = new Intent(RemoteKeyService.this, HomeActivity.class)
                                .putExtra(screenExtra, true)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        startActivity(launchHome);
                    } catch (Throwable ignored) {
                        if (HomeActivity.EXTRA_OPEN_HOME.equals(screenExtra)) {
                            try {
                                performGlobalAction(GLOBAL_ACTION_HOME);
                            } catch (Throwable ignored2) {
                            }
                        }
                    }
                }
            }
        };
        try {
            IntentFilter filter = new IntentFilter(ACTION_REMOTE_NAV_ACTION);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(remoteNavReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(remoteNavReceiver, filter);
            }
        } catch (Throwable ignored) {
            remoteNavReceiver = null;
        }
    }

    private void unregisterRemoteNavReceiver() {
        if (remoteNavReceiver != null) {
            try {
                unregisterReceiver(remoteNavReceiver);
            } catch (Throwable ignored) {
            }
            remoteNavReceiver = null;
        }
    }

    private void registerScreenshotReceiver() {
        unregisterScreenshotReceiver();
        screenshotReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (intent == null || !TvScreenCapture.ACTION_TAKE_SCREENSHOT.equals(intent.getAction())) return;
                String reqId = intent.getStringExtra(TvScreenCapture.EXTRA_REQ_ID);
                TvScreenCapture.handleAccessibilityCaptureRequest(RemoteKeyService.this, reqId);
            }
        };
        try {
            IntentFilter filter = new IntentFilter(TvScreenCapture.ACTION_TAKE_SCREENSHOT);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenshotReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenshotReceiver, filter);
            }
        } catch (Throwable ignored) {
            screenshotReceiver = null;
        }
    }

    private void unregisterScreenshotReceiver() {
        if (screenshotReceiver != null) {
            try {
                unregisterReceiver(screenshotReceiver);
            } catch (Throwable ignored) {
            }
            screenshotReceiver = null;
        }
    }

    private void registerLockScreenReceiver() {
        unregisterLockScreenReceiver();
        lockScreenReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (intent == null || !TvRemoteBridge.ACTION_REMOTE_LOCK_SCREEN.equals(intent.getAction())) return;
                if (Build.VERSION.SDK_INT >= 28) {
                    try {
                        performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
                    } catch (Throwable ignored) {
                    }
                }
            }
        };
        try {
            IntentFilter filter = new IntentFilter(TvRemoteBridge.ACTION_REMOTE_LOCK_SCREEN);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(lockScreenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(lockScreenReceiver, filter);
            }
        } catch (Throwable ignored) {
            lockScreenReceiver = null;
        }
    }

    private void unregisterLockScreenReceiver() {
        if (lockScreenReceiver != null) {
            try {
                unregisterReceiver(lockScreenReceiver);
            } catch (Throwable ignored) {
            }
            lockScreenReceiver = null;
        }
    }

    @Override protected boolean onKeyEvent(KeyEvent event) {
        if (event != null && event.getAction() == KeyEvent.ACTION_DOWN
                && event.getKeyCode() == KeyEvent.KEYCODE_HOME) {
            notifyHomePrewarmOneWay();
        }
        if (pairingAssist.onKeyEvent(this, event)) {
            return true;
        }
        if (mecoolRemap.onKeyEvent(this, event)) {
            return true;
        }
        return RemoteKeys.onKey(this, event);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        pairingAssist.onAccessibilityEvent(this, event);
        contextTracker.onAccessibilityEvent(this, event);
        stremioUiTracker.onAccessibilityEvent(this, event);
        inputFieldSync.onAccessibilityEvent(this, event);
    }

    @Override public void onInterrupt() {
        pairingAssist.onInterrupt();
        inputFieldSync.onInterrupt();
    }

    @Override public void onDestroy() {
        mecoolRemap.detach();
        unbindRemoteHostKeepAlive();
        unregisterRemoteNavReceiver();
        unregisterLockScreenReceiver();
        unregisterScreenshotReceiver();
        subtitleAssist.detach(this);
        stremioUiTracker.detach(this);
        inputFieldSync.detach(this);
        super.onDestroy();
    }
}
