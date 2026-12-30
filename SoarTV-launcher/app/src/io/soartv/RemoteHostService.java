package io.soartv;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;

/**
 * Lightweight bound keep-alive service running in {@code :home} that ensures {@link RemoteControlServer}
 * ({@code :8484}) remains listening and automatically recovers if Android's low-memory killer reclaims
 * {@code :home} while a memory-heavy streaming app (e.g., 4K Stremio) is in the foreground.
 *
 * <p>Also receives non-blocking one-way {@link #TRANSACTION_PREWARM_HOME} hints from {@link RemoteKeyService}
 * ({@code :keys}) the instant the user presses the physical Home button (Method 3C), giving {@code :home}
 * a ~150-250ms head start to pre-decode Continue Watching / hero art during Android's window transition.
 */
public final class RemoteHostService extends Service {
    /** One-way Binder transaction code triggered on physical KEYCODE_HOME press in {@code :keys}. */
    static final int TRANSACTION_PREWARM_HOME = IBinder.FIRST_CALL_TRANSACTION + 1;

    private final Binder binder = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws android.os.RemoteException {
            if (code == TRANSACTION_PREWARM_HOME) {
                try {
                    HomeView.triggerSpeculativePrewarm(getApplicationContext());
                } catch (Throwable ignored) {
                }
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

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
