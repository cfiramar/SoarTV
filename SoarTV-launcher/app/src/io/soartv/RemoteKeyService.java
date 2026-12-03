package io.soartv;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Sees the remote's keys before any app does, so the app buttons work from inside Netflix, Disney and the rest. The
 * system waits for it on every key (up to half a second), so it runs in a process of its own and does next to nothing.
 * Also assists BluetoothPairingDialog on Android 14 / Xiaomi TVs when dialog buttons lack initial D-pad focus.
 */
public class RemoteKeyService extends AccessibilityService {
    private final BluetoothPairingAssist pairingAssist = new BluetoothPairingAssist();
    private final TvInputFieldSync inputFieldSync = new TvInputFieldSync();
    private final TvContextTracker contextTracker = new TvContextTracker();
    private final StremioSubtitleAssist subtitleAssist = new StremioSubtitleAssist();
    private BroadcastReceiver lockScreenReceiver;
    private BroadcastReceiver screenshotReceiver;

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        inputFieldSync.attach(this);
        subtitleAssist.attach(this);
        registerLockScreenReceiver();
        registerScreenshotReceiver();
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
        if (pairingAssist.onKeyEvent(this, event)) {
            return true;
        }
        return RemoteKeys.onKey(this, event);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        pairingAssist.onAccessibilityEvent(this, event);
        contextTracker.onAccessibilityEvent(this, event);
        inputFieldSync.onAccessibilityEvent(this, event);
    }

    @Override public void onInterrupt() {
        pairingAssist.onInterrupt();
        inputFieldSync.onInterrupt();
    }

    @Override public void onDestroy() {
        unregisterLockScreenReceiver();
        unregisterScreenshotReceiver();
        subtitleAssist.detach(this);
        inputFieldSync.detach(this);
        super.onDestroy();
    }
}
