// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Where the phone is, for iOS's Location Services: Android's LocationManager (the fused
 * provider where there is one, else GPS and the network's) gives fixes, and each goes to
 * ikernel as an 'IDLC' record over the battery link (kernel/hostlink.h, kernel/sensors.h).
 * In iOS, idroid-location (guest/location) hands the latest to locationd as its simulated
 * location, which CLLocationManager in every app then reports.
 *
 * Only while iDroid is in front (onStart to onStop): no background location. The fixes go
 * nowhere but to this device's ikernel, and ikernel logs none of them.
 *
 * With the real location turned off (Settings, {@link #REAL}), Android's location is not read
 * at all: iOS is told it is at 0, 0 instead, a fix a second, so apps that wait for one get it.
 */
final class LocationLink {
    private static final String TAG = "iDroid";
    static final int MAGIC = 0x434c4449;          // 'IDLC'
    static final int REQUEST = 41;                // Activity.requestPermissions' code
    private static final long INTERVAL_MS = 1000;
    private static final String ASKED = "location-asked";  // the "panel" preferences' key
    private static final String WIFI_ASKED = "wifi-location-asked";
    /** The "panel" preferences' key: true (the default) gives iOS the real location, false 0, 0. */
    static final String REAL = "location-real";

    private static LocationListener listener;
    private static Handler nullIsland;
    private static Runnable nullIslandFix;

    private LocationLink() {}

    /**
     * Asks for the permission once, at the first start where it is not granted: a no is
     * remembered here, and the user can still grant it later in Android's settings (start
     * checks the grant each time).
     */
    static void ask(Activity a) {
        if (granted(a)) return;
        android.content.SharedPreferences prefs = a.getSharedPreferences("panel", Context.MODE_PRIVATE);
        if (prefs.getBoolean(ASKED, false)) return;
        prefs.edit().putBoolean(ASKED, true).apply();
        a.requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION}, REQUEST);
    }

    /**
     * Asks for the fine location permission WifiLink needs to read the connected network's
     * real SSID/BSSID. Kept separate from ask() so a denial for iOS location does not hide
     * the Wi-Fi name prompt on macOS.
     */
    static void askWifi(Activity a) {
        if (a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
            return;
        android.content.SharedPreferences prefs = a.getSharedPreferences("panel", Context.MODE_PRIVATE);
        if (prefs.getBoolean(WIFI_ASKED, false)) return;
        prefs.edit().putBoolean(WIFI_ASKED, true).apply();
        a.requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION}, REQUEST);
    }

    static boolean granted(Context c) {
        return c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean real(Context c) {
        return c.getSharedPreferences("panel", Context.MODE_PRIVATE).getBoolean(REAL, true);
    }

    /** Fixes from now on: the real ones where the permission is granted, else 0, 0 where chosen. */
    static synchronized void start(Context c) {
        if (listener != null || nullIsland != null) return;
        Context app = c.getApplicationContext();
        if (!real(app)) {
            Handler h = new Handler(Looper.getMainLooper());
            nullIslandFix = new Runnable() {
                @Override
                public void run() {
                    sendNullIsland(app);
                    h.postDelayed(this, INTERVAL_MS);
                }
            };
            nullIsland = h;
            h.post(nullIslandFix);
            return;
        }
        if (!granted(c)) return;
        LocationManager lm = app.getSystemService(LocationManager.class);
        if (lm == null) return;
        LocationListener l = new LocationListener() {
            @Override
            public void onLocationChanged(Location loc) {
                send(app, loc);
            }

            // (Abstract before Android 11: these three have no default there.)
            @Override
            public void onStatusChanged(String provider, int status, Bundle extras) {}

            @Override
            public void onProviderEnabled(String provider) {}

            @Override
            public void onProviderDisabled(String provider) {}
        };
        boolean any = false;
        try {
            // The fused provider (Android 12) is GPS and the networks together; else each.
            String[] providers = Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER)
                    ? new String[] {LocationManager.FUSED_PROVIDER}
                    : new String[] {LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER};
            Location best = null;
            for (String p : providers) {
                if (!lm.getAllProviders().contains(p)) continue;
                lm.requestLocationUpdates(p, INTERVAL_MS, 0f, l, Looper.getMainLooper());
                any = true;
                Location known = lm.getLastKnownLocation(p);
                // The newest by when each was made (the clock the record carries, not the
                // wall clock, which may have been set since).
                if (known != null && (best == null || known.getElapsedRealtimeNanos() > best.getElapsedRealtimeNanos()))
                    best = known;
            }
            if (best != null) send(app, best);  // something at once, until the first fresh fix
        } catch (SecurityException | IllegalArgumentException e) {
            Log.w(TAG, "no location updates", e);
        }
        if (any) listener = l;
    }

    static synchronized void stop(Context c) {
        if (nullIsland != null) {
            nullIsland.removeCallbacks(nullIslandFix);
            nullIsland = null;
            nullIslandFix = null;
        }
        if (listener == null) return;
        LocationManager lm = c.getApplicationContext().getSystemService(LocationManager.class);
        if (lm != null) lm.removeUpdates(listener);
        listener = null;
    }

    private static void send(Context app, Location loc) {
        if (loc == null) return;
        boolean hasSpeed = loc.hasSpeed();
        float rawSpeed = hasSpeed ? loc.getSpeed() : -1f;
        // When the fix was made (CLOCK_BOOTTIME, ikernel's clock too): a last known fix, or
        // one replayed to a system booted later, keeps its true age.
        BatteryLink.post(app, record(loc.getLatitude(), loc.getLongitude(),
                loc.hasAltitude() ? (float) loc.getAltitude() : Float.NaN,
                loc.hasAccuracy() && loc.getAccuracy() > 0 ? loc.getAccuracy() : 65f,
                Build.VERSION.SDK_INT >= 26 && loc.hasVerticalAccuracy() ? loc.getVerticalAccuracyMeters() : -1f,
                MotionAxes.filterSpeed(hasSpeed, rawSpeed),
                MotionAxes.filterCourse(loc.hasBearing(), loc.hasBearing() ? loc.getBearing() : -1f, hasSpeed, rawSpeed),
                loc.getElapsedRealtimeNanos()));
    }

    /** 0, 0 at sea level, made now: what iOS is told with the real location turned off. */
    private static void sendNullIsland(Context app) {
        BatteryLink.post(app, record(0, 0, 0f, 5f, 5f, 0f, -1f, SystemClock.elapsedRealtimeNanos()));
    }

    /** An 'IDLC' record (kernel/sensors.h): where, how high, how sure, how fast, which way, when. */
    static byte[] record(double latitude, double longitude, float altitude, float accuracy,
            float verticalAccuracy, float speed, float bearing, long elapsedNanos) {
        ByteBuffer b = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(MAGIC);
        b.putDouble(latitude);
        b.putDouble(longitude);
        b.putFloat(altitude);
        b.putFloat(accuracy);
        b.putFloat(verticalAccuracy);
        b.putFloat(speed);
        b.putFloat(bearing);
        b.putLong(elapsedNanos);
        return b.array();
    }
}
