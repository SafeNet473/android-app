package org.safenet.relay;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * This phone's location, for alerts and the home screen. The phone's last saved
 * location can be old or missing (Android keeps none for an app in the background),
 * so a FALL/SOS asks for a fresh fix as soon as its cancel window opens, from every
 * location source that is on, for at most FIX_TIMEOUT_MS. The alert then uses the
 * newest location known, and says how old it is.
 * Main thread only.
 */
final class PhoneLocation {
    private static final String TAG = "SafeNetRelay";
    static final long FIX_TIMEOUT_MS = 15000;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Location fresh;     // best fix from our own requests
    private static boolean busy;
    private static String lastError = "";

    private PhoneLocation() {
    }

    static boolean permitted(Context ctx) {
        return ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Is location switched on in the phone's quick settings? */
    static boolean switchedOn(Context ctx) {
        LocationManager lm = ctx.getSystemService(LocationManager.class);
        if (lm == null) return false;
        if (Build.VERSION.SDK_INT >= 28) return lm.isLocationEnabled();
        return !lm.getProviders(true).isEmpty();
    }

    static boolean busy() {
        return busy;
    }

    /** Why the last request got nothing, or "". */
    static String lastError() {
        return lastError;
    }

    /** The newest location known: our own fixes, or any source's last saved one. */
    static Location best(Context ctx) {
        Location best = fresh;
        if (!permitted(ctx)) return best;
        LocationManager lm = ctx.getSystemService(LocationManager.class);
        if (lm == null) return best;
        try {
            for (String prov : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(prov);
                if (better(l, best)) best = l;
            }
        } catch (SecurityException e) {
            // no location access right now (e.g. background without "all the time")
        }
        return best;
    }

    /** Age of a location in ms (by the clock that ignores time-zone and clock changes). */
    static long ageMs(Location l) {
        return Math.max(0, (SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos()) / 1000000L);
    }

    static String mapUrl(Location l) {
        return String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", l.getLatitude(), l.getLongitude());
    }

    /** "+-12 m, 3 min old" */
    static String accuracyAndAge(Location l) {
        return "+-" + Math.round(l.getAccuracy()) + " m, " + ageWords(ageMs(l));
    }

    static String ageWords(long ms) {
        long s = ms / 1000;
        if (s < 60) return "just now";
        if (s < 3600) return s / 60 + " min old";
        if (s < 172800) return s / 3600 + " h old";
        return s / 86400 + " days old";
    }

    /** Newer by more than 30 s wins; otherwise the more accurate one. */
    private static boolean better(Location l, Location than) {
        if (l == null) return false;
        if (than == null) return true;
        long dt = l.getElapsedRealtimeNanos() - than.getElapsedRealtimeNanos();
        if (dt > 30_000_000_000L) return true;
        if (dt < -30_000_000_000L) return false;
        return l.getAccuracy() < than.getAccuracy();
    }

    /**
     * Asks every location source that is on for one fresh fix, for at most
     * FIX_TIMEOUT_MS. Does nothing if a request is already running.
     */
    static void refresh(Context ctx) {
        if (busy) return;
        if (!permitted(ctx)) {
            lastError = "location is not allowed for SafeNet";
            return;
        }
        final LocationManager lm = ctx.getSystemService(LocationManager.class);
        if (lm == null) return;
        List<String> provs = new ArrayList<>();
        for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused"}) {
            try {
                if (lm.isProviderEnabled(p)) provs.add(p);
            } catch (RuntimeException ignored) {
                // a provider this phone does not have
            }
        }
        if (provs.isEmpty()) {
            lastError = "location is switched off on this phone";
            return;
        }
        busy = true;
        lastError = "";
        final int[] left = {provs.size()};
        final boolean[] finished = {false};
        final CancellationSignal cancel = new CancellationSignal();
        final List<LocationListener> listeners = new ArrayList<>();

        final Runnable finish = new Runnable() {
            @Override
            public void run() {
                if (finished[0]) return;
                finished[0] = true;
                MAIN.removeCallbacks(this);
                cancel.cancel();
                for (LocationListener ll : listeners) {
                    try {
                        lm.removeUpdates(ll);
                    } catch (RuntimeException ignored) {
                    }
                }
                busy = false;
                if (lastError.isEmpty() && (fresh == null || ageMs(fresh) > FIX_TIMEOUT_MS + 5000)) {
                    lastError = "no new fix in " + FIX_TIMEOUT_MS / 1000 + " s (indoors?)";
                }
            }
        };
        MAIN.postDelayed(finish, FIX_TIMEOUT_MS);

        for (final String p : provs) {
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    lm.getCurrentLocation(p, cancel, ctx.getMainExecutor(), l -> got(p, l, left, finish));
                } else {
                    LocationListener ll = new LocationListener() {
                        @Override
                        public void onLocationChanged(Location l) {
                            got(p, l, left, finish);
                        }

                        // Abstract before Android 11: must exist or the phone crashes calling them.
                        @Override
                        public void onStatusChanged(String provider, int status, Bundle extras) {
                        }

                        @Override
                        public void onProviderEnabled(String provider) {
                        }

                        @Override
                        public void onProviderDisabled(String provider) {
                            got(p, null, left, finish);
                        }
                    };
                    listeners.add(ll);
                    lm.requestSingleUpdate(p, ll, Looper.getMainLooper());
                }
            } catch (RuntimeException e) { // SecurityException in the background, bad provider
                Log.w(TAG, "location from " + p + " failed: " + e);
                lastError = e instanceof SecurityException
                        ? "Android refused location in the background (allow it \"all the time\")"
                        : "location request failed";
                got(p, null, left, finish);
            }
        }
    }

    private static void got(String prov, Location l, int[] left, Runnable finish) {
        if (l != null) {
            Log.i(TAG, "location from " + prov + ": +-" + Math.round(l.getAccuracy()) + " m");
            if (better(l, fresh)) fresh = l;
        }
        if (--left[0] <= 0) finish.run();
    }
}
