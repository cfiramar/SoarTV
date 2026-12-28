package io.soartv;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;

/**
 * Lightweight bound keep-alive service running in {@code :home} that ensures {@link RemoteControlServer}
 * ({@code :8484}) remains listening and automatically recovers if Android's low-memory killer reclaims
 * {@code :home} while a memory-heavy streaming app (e.g., 4K Stremio) is in the foreground.
 *
 * <p><b>Why:</b> {@link RemoteKeyService} ({@code :keys}, AccessibilityService) binds to this service
 * with {@link android.content.Context#BIND_AUTO_CREATE}. Because {@code onCreate()} only starts the
 * lightweight HTTP server without inflating {@link HomeView} or 4K backdrops, background restarts use
 * minimal RAM while keeping the phone Companion Remote continuously connected.
 */
public final class RemoteHostService extends Service {
    private final IBinder binder = new Binder();

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            RemoteControlServer.get(getApplicationContext()).ensureStarted();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        try {
            RemoteControlServer.get(getApplicationContext()).ensureStarted();
        } catch (Throwable ignored) {
        }
        return binder;
    }
}
