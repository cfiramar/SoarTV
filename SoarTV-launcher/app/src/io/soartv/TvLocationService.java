package io.soartv;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Native Android TV Location Service integration for automatic local weather and sunrise/sunset.
 *
 * <p><b>Why:</b> Android TV devices (Google TV, Xiaomi, MECOOL, Sony, TCL) maintain network/fused
 * location fixes via system Location Services, yet falling back solely to IANA timezones (such as
 * {@code Asia/Jerusalem}) places users in the wrong city and elevation for weather. Encapsulating
 * Android {@link LocationManager}, permission handling, move-threshold gating, and reverse geocoding
 * here keeps location concerns strictly decoupled from {@link HomeData}, {@link DreamView}, and UI views.
 *
 * <p><b>What:</b>
 * <ul>
 *   <li>Uses privacy-friendly {@code ACCESS_COARSE_LOCATION} (~1-2 km city-level accuracy) with
 *       Zero-PC loopback ADB self-grant when available and standard Android TV runtime permission fallback.</li>
 *   <li>Queries {@link LocationManager} ({@code fused} &rarr; {@code network}) using cached fixes when
 *       fresh and bounded 10-second one-shot {@code getCurrentLocation} requests when stale or empty.</li>
 *   <li>Reverse-geocodes coordinates to a localized city name via Android's built-in {@link Geocoder},
 *       with a keyless HTTPS BigDataCloud fallback for devices without GMS Geocoder.</li>
 *   <li>Exposes pure static validation, Haversine distance, jitter-gating, and JSON parsing helpers
 *       for headless JVM unit tests.</li>
 * </ul>
 */
final class TvLocationService {

    static final String PERM_COARSE_LOCATION = "android.permission.ACCESS_COARSE_LOCATION";
    static final String PERM_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION";
    static final int REQ_CODE_LOCATION = 8425;

    /** Minimum movement (km) before replacing an existing live location-service fix in the same city. */
    static final double SIGNIFICANT_MOVE_KM = 1.5;

    /** Refresh cadence for stationary TVs (also refreshed immediately on network change or manual Detect Now). */
    static final long REFRESH_INTERVAL_MS = 6 * 60 * 60_000L;

    /** Maximum cached Android provider fix age before requesting a fresh one-shot location fix. */
    static final long MAX_CACHED_FIX_AGE_MS = 6 * 60 * 60_000L;

    /** Maximum time to wait for a one-shot {@code getCurrentLocation} response before cancelling. */
    static final long LOCATION_REQUEST_TIMEOUT_MS = 10_000L;

    /** Timeout for Android {@link Geocoder} / HTTPS reverse-geocoding lookup. */
    static final long REVERSE_GEOCODE_TIMEOUT_MS = 5_000L;

    /** Minimum retry backoff after an unsuccessful background location attempt. */
    private static final long FAILURE_BACKOFF_MS = 15 * 60_000L;

    /** Earth mean radius in kilometers for Haversine calculations. */
    private static final double EARTH_RADIUS_KM = 6371.0088;

    static final String STATUS_OK = "ok";
    static final String STATUS_UNCHANGED = "unchanged";
    static final String STATUS_DISABLED_IN_PREFS = "disabled_in_prefs";
    static final String STATUS_NO_PERMISSION = "no_permission";
    static final String STATUS_SYSTEM_LOCATION_OFF = "system_location_off";
    static final String STATUS_NO_FIX = "no_fix";
    static final String STATUS_ERROR = "error";

    /** Immutable outcome returned to callers after a location refresh attempt. */
    static final class Result {
        final boolean ok;
        final boolean changed;
        final String status;
        final String city;
        final String latitude;
        final String longitude;
        final String detail;

        Result(boolean ok, boolean changed, String status, String city, String latitude, String longitude, String detail) {
            this.ok = ok;
            this.changed = changed;
            this.status = status != null ? status : STATUS_ERROR;
            this.city = city != null ? city : "";
            this.latitude = latitude != null ? latitude : "";
            this.longitude = longitude != null ? longitude : "";
            this.detail = detail != null ? detail : "";
        }
    }

    interface Callback {
        void onComplete(Result result);
    }

    private static TvLocationService instance;

    static synchronized TvLocationService get(Context c) {
        if (instance == null) {
            instance = new TvLocationService(c.getApplicationContext());
        }
        return instance;
    }

    private final Context appContext;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "soartv-location");
        t.setDaemon(true);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean refreshing;
    private volatile long lastSuccessAtMs;
    private volatile long lastFailureAtMs;

    private TvLocationService(Context appContext) {
        this.appContext = appContext;
    }

    // MARK: - Pure Static Logic (Headless JVM Testable)

    /** Returns true when latitude and longitude are finite, in valid WGS-84 bounds, and not Null Island (0, 0). */
    static boolean isValidCoordinates(double lat, double lon) {
        if (Double.isNaN(lat) || Double.isInfinite(lat) || Double.isNaN(lon) || Double.isInfinite(lon)) {
            return false;
        }
        if (lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) {
            return false;
        }
        return Math.abs(lat) > 0.0001 || Math.abs(lon) > 0.0001;
    }

    /** Formats degrees to 3 decimal places (~110m city/neighborhood weather accuracy without street-level precision). */
    static String formatCoordinate(double degrees) {
        if (Double.isNaN(degrees) || Double.isInfinite(degrees)) return "0.000";
        return String.format(Locale.US, "%.3f", degrees);
    }

    /** Computes great-circle Haversine distance in kilometers between two WGS-84 coordinates. */
    static double distanceKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2.0) * Math.sin(dLat / 2.0)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2.0) * Math.sin(dLon / 2.0);
        double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1.0 - a)));
        return EARTH_RADIUS_KM * c;
    }

    /**
     * Decides whether a freshly detected location-service fix should update saved weather prefs.
     * Always upgrades non-location-service sources (timezone/config/cloud/manual), blank city names,
     * changed city names, or movements &ge; {@link #SIGNIFICANT_MOVE_KM}; suppresses sub-threshold
     * Android 12+ coarse-fuzzing jitter within the same city.
     */
    static boolean shouldAcceptDetectedLocation(
            String currentCity,
            String currentLat,
            String currentLon,
            String currentSource,
            String detectedCity,
            double newLat,
            double newLon
    ) {
        if (!isValidCoordinates(newLat, newLon)) return false;
        if (!Prefs.LOCATION_SOURCE_SERVICE.equals(currentSource)) return true;

        String curCity = currentCity != null ? currentCity.trim() : "";
        String nextCity = detectedCity != null ? detectedCity.trim() : "";
        if (!nextCity.isEmpty() && !nextCity.equalsIgnoreCase(curCity)) {
            return true;
        }

        double prevLat = parseDoubleOrNaN(currentLat);
        double prevLon = parseDoubleOrNaN(currentLon);
        if (!isValidCoordinates(prevLat, prevLon)) return true;
        return distanceKm(prevLat, prevLon, newLat, newLon) >= SIGNIFICANT_MOVE_KM;
    }

    /**
     * Returns true when a household cloud {@code default_location} payload should be applied to this TV.
     * Prevents stale household defaults (e.g., another room or a previous fallback) from overwriting an
     * active TV's live Android Location Service fix while automatic TV location is enabled.
     */
    static boolean shouldApplyCloudDefaultLocation(boolean autoLocationEnabled, String currentLocationSource) {
        return !(autoLocationEnabled && Prefs.LOCATION_SOURCE_SERVICE.equals(currentLocationSource));
    }

    /** Picks the cleanest human-readable city name from Android {@link Address} components, skipping postal codes. */
    static String extractCityFromAddressParts(String locality, String subAdmin, String admin) {
        for (String candidate : new String[] {locality, subAdmin, admin}) {
            String clean = cleanCityCandidate(candidate);
            if (!clean.isEmpty()) return clean;
        }
        return "";
    }

    /** Parses BigDataCloud client reverse-geocode JSON ({@code city} &rarr; {@code locality} &rarr; {@code principalSubdivision}). */
    static String parseReverseGeocodeJson(String json) {
        if (json == null || json.trim().isEmpty()) return "";
        try {
            Map<String, Object> obj = CloudVaultCrypto.JsonCodec.parseJsonObject(json);
            if (obj == null || obj.isEmpty()) return "";
            for (String key : new String[] {"city", "locality", "principalSubdivision"}) {
                String clean = cleanCityCandidate(CloudVaultCrypto.JsonCodec.optString(obj, key, ""));
                if (!clean.isEmpty()) return clean;
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    /** Formats a concise status value for Settings rows (e.g., {@code "Seattle · Auto"} or {@code "Permission Needed"}). */
    static String formatLocationSummary(
            String city,
            boolean autoEnabled,
            boolean hasPermission,
            boolean systemEnabled,
            String source
    ) {
        String safeCity = city != null ? city.trim() : "";
        if (autoEnabled) {
            if (!hasPermission) return "Permission Needed";
            if (!systemEnabled) return "Location Off";
            return safeCity.isEmpty() ? "Auto" : (safeCity + " \u00B7 Auto");
        }
        return safeCity.isEmpty() ? "Manual" : (safeCity + " \u00B7 Manual");
    }

    private static String cleanCityCandidate(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        // Reject purely numeric/hyphen postal codes such as "520123" or "10001-1234"
        boolean hasLetter = false;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetter(s.charAt(i))) {
                hasLetter = true;
                break;
            }
        }
        return hasLetter ? s : "";
    }

    private static double parseDoubleOrNaN(String raw) {
        if (raw == null || raw.trim().isEmpty()) return Double.NaN;
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException ignored) {
            return Double.NaN;
        }
    }

    // MARK: - Android Runtime Permissions & System State

    /** Returns true if SoarTV holds approximate ({@code ACCESS_COARSE_LOCATION}) or fine location permission. */
    static boolean hasLocationPermission(Context c) {
        if (c == null) return false;
        try {
            return c.checkSelfPermission(PERM_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    || c.checkSelfPermission(PERM_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Returns true if SoarTV holds precise ({@code ACCESS_FINE_LOCATION}) permission. */
    static boolean hasFineLocationPermission(Context c) {
        if (c == null) return false;
        try {
            return c.checkSelfPermission(PERM_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Returns true if Android TV's system Location setting is currently enabled. */
    static boolean isSystemLocationEnabled(Context c) {
        if (c == null) return false;
        try {
            LocationManager lm = c.getSystemService(LocationManager.class);
            if (lm == null) return false;
            if (Build.VERSION.SDK_INT >= 28) {
                return lm.isLocationEnabled();
            }
            return lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
                    || lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Ensures {@code ACCESS_COARSE_LOCATION} is granted on the TV, attempting a silent Zero-PC
     * loopback ADB {@code pm grant} first and falling back to Android's standard runtime permission dialog.
     */
    static void ensureLocationPermission(final Activity activity, final Runnable onReady) {
        if (activity == null) {
            if (onReady != null) onReady.run();
            return;
        }
        if (hasLocationPermission(activity)) {
            if (onReady != null) onReady.run();
            return;
        }
        final Context appCtx = activity.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                Adb adb = Adb.connectSignedOnly(appCtx);
                if (adb != null) {
                    try {
                        adb.shell("pm grant " + appCtx.getPackageName() + " " + PERM_COARSE_LOCATION);
                    } finally {
                        adb.close();
                    }
                }
            } catch (Throwable ignored) {
            }
            main.post(() -> {
                if (hasLocationPermission(activity)) {
                    if (onReady != null) onReady.run();
                    return;
                }
                try {
                    activity.requestPermissions(new String[] {PERM_COARSE_LOCATION}, REQ_CODE_LOCATION);
                } catch (Throwable ignored) {
                    if (onReady != null) onReady.run();
                }
            });
        }, "soartv-loc-perm").start();
    }

    // MARK: - Live Location Detection & Weather Sync

    /** Clears cooldown so the next background refresh re-checks location (e.g., after a network/Wi-Fi change). */
    void invalidateCooldown() {
        lastSuccessAtMs = 0L;
        lastFailureAtMs = 0L;
    }

    /**
     * Refreshes location asynchronously on a daemon background thread if automatic TV location is enabled
     * (or if {@code force == true}) and cooldown has elapsed. Never blocks the 60fps UI thread.
     */
    void refreshIfStaleAsync(final boolean force, final Callback callback) {
        if (!force && !Prefs.autoLocation()) {
            deliver(callback, new Result(false, false, STATUS_DISABLED_IN_PREFS,
                    Prefs.city(), Prefs.latitude(), Prefs.longitude(), "Automatic TV location is turned off"));
            return;
        }
        long now = System.currentTimeMillis();
        if (!force) {
            if (lastSuccessAtMs != 0L && now >= lastSuccessAtMs && now - lastSuccessAtMs < REFRESH_INTERVAL_MS
                    && Prefs.LOCATION_SOURCE_SERVICE.equals(Prefs.locationSource())) {
                return;
            }
            if (lastFailureAtMs != 0L && now >= lastFailureAtMs && now - lastFailureAtMs < FAILURE_BACKOFF_MS) {
                return;
            }
        }
        if (refreshing) {
            if (force && callback != null) {
                deliver(callback, new Result(false, false, STATUS_UNCHANGED,
                        Prefs.city(), Prefs.latitude(), Prefs.longitude(), "Location check already in progress"));
            }
            return;
        }
        refreshing = true;
        io.execute(() -> {
            try {
                Result res = resolveAndApplyLocationSync(force);
                if (res.ok) {
                    lastSuccessAtMs = System.currentTimeMillis();
                    lastFailureAtMs = 0L;
                } else if (!STATUS_DISABLED_IN_PREFS.equals(res.status)) {
                    lastFailureAtMs = System.currentTimeMillis();
                }
                deliver(callback, res);
            } catch (Throwable t) {
                lastFailureAtMs = System.currentTimeMillis();
                AppLog.w("location: unexpected error: " + t.getMessage());
                deliver(callback, new Result(false, false, STATUS_ERROR,
                        Prefs.city(), Prefs.latitude(), Prefs.longitude(), String.valueOf(t.getMessage())));
            } finally {
                refreshing = false;
            }
        });
    }

    private Result resolveAndApplyLocationSync(boolean force) {
        if (!force && !Prefs.autoLocation()) {
            return new Result(false, false, STATUS_DISABLED_IN_PREFS,
                    Prefs.city(), Prefs.latitude(), Prefs.longitude(), "Automatic location disabled");
        }
        if (!hasLocationPermission(appContext)) {
            return new Result(false, false, STATUS_NO_PERMISSION,
                    Prefs.city(), Prefs.latitude(), Prefs.longitude(), "Location permission not granted");
        }
        LocationManager lm = appContext.getSystemService(LocationManager.class);
        if (lm == null || !isSystemLocationEnabled(appContext)) {
            return new Result(false, false, STATUS_SYSTEM_LOCATION_OFF,
                    Prefs.city(), Prefs.latitude(), Prefs.longitude(), "TV Location Service is turned off");
        }

        Location best = queryLastKnownLocation(lm);
        boolean needFresh = force || best == null || isFixStale(best);
        if (needFresh) {
            Location fresh = requestOneShotFix(lm);
            if (fresh != null && isValidCoordinates(fresh.getLatitude(), fresh.getLongitude())) {
                best = fresh;
            }
        }
        if (best == null || !isValidCoordinates(best.getLatitude(), best.getLongitude())) {
            AppLog.w("location: no valid fix from Android TV LocationManager");
            return new Result(false, false, STATUS_NO_FIX,
                    Prefs.city(), Prefs.latitude(), Prefs.longitude(), "TV Location Service returned no fix yet");
        }

        double lat = best.getLatitude();
        double lon = best.getLongitude();
        String latStr = formatCoordinate(lat);
        String lonStr = formatCoordinate(lon);

        String resolvedCity = reverseGeocodeCitySync(lat, lon);
        if (resolvedCity.isEmpty()) {
            resolvedCity = Prefs.city();
        }

        boolean shouldUpdate = force || shouldAcceptDetectedLocation(
                Prefs.city(), Prefs.latitude(), Prefs.longitude(), Prefs.locationSource(),
                resolvedCity, lat, lon);

        if (shouldUpdate) {
            Prefs.setDetectedLocation(resolvedCity, latStr, lonStr);
            HomeData hd = HomeData.get(appContext);
            hd.settingsChanged();
            hd.refreshIfStale();
            AppLog.i("location: updated via TV Location Service (" + best.getProvider() + ") -> "
                    + (resolvedCity.isEmpty() ? "(unnamed)" : resolvedCity) + " [" + latStr + "," + lonStr + "]");
            return new Result(true, true, STATUS_OK, resolvedCity, latStr, lonStr, best.getProvider());
        }

        AppLog.i("location: confirmed via TV Location Service (" + best.getProvider() + ") -> "
                + resolvedCity + " [" + latStr + "," + lonStr + "] (unchanged)");
        return new Result(true, false, STATUS_UNCHANGED, resolvedCity, latStr, lonStr, best.getProvider());
    }

    private Location queryLastKnownLocation(LocationManager lm) {
        List<String> providers = candidateProviders(lm, hasFineLocationPermission(appContext));
        Location best = null;
        for (String provider : providers) {
            try {
                Location loc = lm.getLastKnownLocation(provider);
                if (loc == null || !isValidCoordinates(loc.getLatitude(), loc.getLongitude())) continue;
                if (best == null || isBetterLocation(loc, best)) {
                    best = loc;
                }
            } catch (RuntimeException ignored) {
            }
        }
        return best;
    }

    private Location requestOneShotFix(LocationManager lm) {
        if (Build.VERSION.SDK_INT < 30) return null;
        List<String> providers = candidateProviders(lm, hasFineLocationPermission(appContext));
        for (String provider : providers) {
            if (!isProviderUsable(lm, provider)) continue;
            final AtomicReference<Location> ref = new AtomicReference<>(null);
            final CountDownLatch latch = new CountDownLatch(1);
            final CancellationSignal cancel = new CancellationSignal();
            try {
                // Direct executor avoids single-thread 'io' executor deadlock while latch.await() blocks on 'io'.
                lm.getCurrentLocation(provider, cancel, Runnable::run, loc -> {
                    ref.set(loc);
                    latch.countDown();
                });
                if (!latch.await(LOCATION_REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    cancel.cancel();
                }
                Location got = ref.get();
                if (got != null && isValidCoordinates(got.getLatitude(), got.getLongitude())) {
                    return got;
                }
            } catch (RuntimeException e) {
                cancel.cancel();
            } catch (InterruptedException ie) {
                cancel.cancel();
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    private static List<String> candidateProviders(LocationManager lm, boolean hasFine) {
        List<String> out = new ArrayList<>(3);
        if (Build.VERSION.SDK_INT >= 31 && isProviderUsable(lm, LocationManager.FUSED_PROVIDER)) {
            out.add(LocationManager.FUSED_PROVIDER);
        }
        if (isProviderUsable(lm, LocationManager.NETWORK_PROVIDER)) {
            out.add(LocationManager.NETWORK_PROVIDER);
        }
        if (hasFine && isProviderUsable(lm, LocationManager.GPS_PROVIDER)) {
            out.add(LocationManager.GPS_PROVIDER);
        }
        return out;
    }

    private static boolean isProviderUsable(LocationManager lm, String provider) {
        if (lm == null || provider == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                return lm.hasProvider(provider) && lm.isProviderEnabled(provider);
            }
            List<String> all = lm.getAllProviders();
            return all != null && all.contains(provider) && lm.isProviderEnabled(provider);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static boolean isFixStale(Location loc) {
        if (loc == null) return true;
        try {
            long elapsedNanos = loc.getElapsedRealtimeNanos();
            if (elapsedNanos > 0L) {
                long ageMs = (SystemClock.elapsedRealtimeNanos() - elapsedNanos) / 1_000_000L;
                if (ageMs >= 0L) return ageMs > MAX_CACHED_FIX_AGE_MS;
            }
        } catch (Throwable ignored) {
        }
        long t = loc.getTime();
        if (t <= 0L) return true;
        long ageMs = System.currentTimeMillis() - t;
        return ageMs < 0L || ageMs > MAX_CACHED_FIX_AGE_MS;
    }

    private static boolean isBetterLocation(Location candidate, Location currentBest) {
        if (currentBest == null) return true;
        long delta = candidate.getTime() - currentBest.getTime();
        if (delta > 15 * 60_000L) return true;
        if (delta < -15 * 60_000L) return false;
        return candidate.getAccuracy() > 0f && (currentBest.getAccuracy() <= 0f || candidate.getAccuracy() < currentBest.getAccuracy());
    }

    // MARK: - Reverse Geocoding (Android Geocoder -> Keyless BigDataCloud Fallback)

    private String reverseGeocodeCitySync(double lat, double lon) {
        Locale preferred = safeUiLocale();
        String city = reverseGeocodeViaAndroidGeocoder(lat, lon, preferred);
        if (city.isEmpty() && !Locale.US.getLanguage().equals(preferred.getLanguage())) {
            city = reverseGeocodeViaAndroidGeocoder(lat, lon, Locale.US);
        }
        if (!city.isEmpty()) return city;

        String lang = preferred.getLanguage();
        if (lang == null || lang.isEmpty()) lang = "en";
        return reverseGeocodeViaBigDataCloud(lat, lon, lang);
    }

    @SuppressWarnings("deprecation")
    private String reverseGeocodeViaAndroidGeocoder(double lat, double lon, Locale locale) {
        try {
            if (!Geocoder.isPresent()) return "";
            Geocoder geocoder = new Geocoder(appContext, locale);
            if (Build.VERSION.SDK_INT >= 33) {
                final AtomicReference<List<Address>> ref = new AtomicReference<>(null);
                final CountDownLatch latch = new CountDownLatch(1);
                geocoder.getFromLocation(lat, lon, 1, new Geocoder.GeocodeListener() {
                    @Override
                    public void onGeocode(List<Address> addresses) {
                        ref.set(addresses);
                        latch.countDown();
                    }

                    @Override
                    public void onError(String errorMessage) {
                        latch.countDown();
                    }
                });
                latch.await(REVERSE_GEOCODE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                return firstCityFromAddresses(ref.get());
            }
            return firstCityFromAddresses(geocoder.getFromLocation(lat, lon, 1));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String firstCityFromAddresses(List<Address> list) {
        if (list == null || list.isEmpty()) return "";
        for (Address a : list) {
            if (a == null) continue;
            String city = extractCityFromAddressParts(a.getLocality(), a.getSubAdminArea(), a.getAdminArea());
            if (!city.isEmpty()) return city;
        }
        return "";
    }

    private static String reverseGeocodeViaBigDataCloud(double lat, double lon, String lang) {
        HttpURLConnection conn = null;
        try {
            String url = "https://api.bigdatacloud.net/data/reverse-geocode-client?latitude="
                    + formatCoordinate(lat)
                    + "&longitude=" + formatCoordinate(lon)
                    + "&localityLanguage=" + lang;
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout((int) REVERSE_GEOCODE_TIMEOUT_MS);
            conn.setReadTimeout((int) REVERSE_GEOCODE_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "SoarTV");
            if (conn.getResponseCode() != 200) return "";
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return parseReverseGeocodeJson(out.toString(StandardCharsets.UTF_8.name()));
            }
        } catch (IOException | RuntimeException ignored) {
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static Locale safeUiLocale() {
        try {
            Locale l = Ui.locale();
            return l != null ? l : Locale.getDefault();
        } catch (Throwable ignored) {
            return Locale.getDefault();
        }
    }

    private void deliver(final Callback cb, final Result res) {
        if (cb == null) return;
        main.post(() -> cb.onComplete(res));
    }
}
