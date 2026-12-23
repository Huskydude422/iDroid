// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * iOS's notifications, shown by Android: NotificationRelay the other way round. While Settings'
 * switch is on and iOS runs (BackgroundService), idroid-notify (guest/notify/mirror.m) tells of
 * each over a socket in the root, which only this app can reach. Each iOS app has a channel of
 * its own, with its name, and its icon is on its notifications. Their buttons and replies go
 * back to iOS, and a tap opens the app there.
 *
 * What notifications say goes to Android's notifications and nowhere else: no log, no file.
 */
final class NotificationMirror {
    private static final String TAG = "iDroid";
    /** The "panel" preferences' key of the switch. */
    static final String ENABLED = "notification-mirror";
    static final int REQUEST = 0x6e6d;
    private static final String SOCKET = "private/var/mobile/Library/idroid-mirror.sock";
    private static final String PREFIX = "ios:";  // of channels and of notifications' tags
    private static final String GROUP = "ios", QUIET = PREFIX + "quiet";
    private static final int NOTIFICATION = 6;
    private static final String PRESS = "dev.idroid.panel.IOS_NOTIFICATION", REPLY = "text";
    private static final long RETRY_MS = 5000;

    private static NotificationMirror running;  // main thread
    private static volatile boolean inFront;

    private final Context context;
    private final NotificationManager manager;
    private final SharedPreferences prefs;
    private final SharedPreferences.OnSharedPreferenceChangeListener changed = (p, key) -> {
        if (ENABLED.equals(key)) wake();
    };
    private final Map<String, Bitmap> icons = new HashMap<>();  // this connection's, its thread's
    private boolean stopped;        // under this
    private HostSocket socket;      // under this

    private NotificationMirror(Context context) {
        this.context = context;
        manager = context.getSystemService(NotificationManager.class);
        prefs = context.getSharedPreferences("panel", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) {
        return c.getSharedPreferences("panel", Context.MODE_PRIVATE).getBoolean(ENABLED, false);
    }

    /** Whether Android lets this app post notifications. */
    static boolean granted(Context c) {
        return (Build.VERSION.SDK_INT < 33
                || c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                && c.getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    /** iOS runs (BackgroundService's life, on the main thread). */
    static void start(Context c) {
        if (running != null || !Device.current(c).companion()) return;
        running = new NotificationMirror(c);
        running.prefs.registerOnSharedPreferenceChangeListener(running.changed);
        Thread t = new Thread(running::run, "notification mirror");
        t.setDaemon(true);
        t.start();
    }

    static void stop() {
        NotificationMirror m = running;
        running = null;
        if (m == null) return;
        m.prefs.unregisterOnSharedPreferenceChangeListener(m.changed);
        synchronized (m) { m.stopped = true; }
        m.wake();
    }

    /** iOS's screen is in front: iOS shows its own banner there, and Android's stays quiet. */
    static void setInFront(boolean front) { inFront = front; }

    // ---- the connection ------------------------------------------------------------------------

    /** Ends the connection or the wait for one, so that run looks again. */
    private synchronized void wake() {
        if (socket != null && (stopped || !prefs.getBoolean(ENABLED, false))) {
            try { socket.close(); } catch (IOException ignored) { }
        }
        notifyAll();
    }

    private void run() {
        while (true) {
            HostSocket s = null;
            synchronized (this) {
                if (stopped) break;
                boolean on = prefs.getBoolean(ENABLED, false);
                if (on) {
                    try {
                        s = socket = HostSocket.connect(new File(new File(Kernel.home(context), "root"), SOCKET));
                    } catch (IOException | RuntimeException e) {
                        // iOS is still starting.
                    }
                }
                if (s == null) {
                    try {
                        if (on) wait(RETRY_MS); else wait();
                    } catch (InterruptedException e) {
                        break;
                    }
                    continue;
                }
            }
            Log.i(TAG, "notification mirror: connected to iOS");
            clear();  // an earlier connection's, which iOS tells again
            icons.clear();
            try (BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = in.readLine()) != null; ) take(line);
            } catch (IOException ignored) {
                // iOS ended, or the switch is off.
            }
            synchronized (this) { socket = null; }
            clear();
        }
        clear();
    }

    private void take(String line) {
        try {
            JSONObject m = new JSONObject(line);
            switch (m.optString("op")) {
                case "icon":
                    byte[] png = Base64.decode(m.getString("png"), Base64.DEFAULT);
                    Bitmap icon = BitmapFactory.decodeByteArray(png, 0, png.length);
                    if (icon != null) icons.put(m.getString("pkg"), icon);
                    break;
                case "post": post(m); break;
                case "remove": manager.cancel(PREFIX + m.getString("key"), NOTIFICATION); break;
                default:
            }
        } catch (JSONException | RuntimeException e) {
            Log.w(TAG, "notification mirror: one left out: " + e.getClass().getSimpleName());
        }
    }

    private synchronized void send(JSONObject m) {
        if (socket == null) return;
        try {
            OutputStream out = socket.getOutputStream();
            out.write((m + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w(TAG, "notification mirror: iOS did not get a press");
        }
    }

    // ---- Android's notifications ---------------------------------------------------------------

    private void clear() {
        for (StatusBarNotification n : manager.getActiveNotifications())
            if (n.getId() == NOTIFICATION && n.getTag() != null && n.getTag().startsWith(PREFIX)) manager.cancel(n.getTag(), NOTIFICATION);
    }

    private String channel(String app, String name, boolean quiet) {
        manager.createNotificationChannelGroup(new NotificationChannelGroup(GROUP, context.getString(R.string.mirror_title)));
        String id = quiet ? QUIET : PREFIX + app;
        NotificationChannel c = new NotificationChannel(id, quiet ? context.getString(R.string.mirror_quiet) : name,
                quiet ? NotificationManager.IMPORTANCE_LOW : NotificationManager.IMPORTANCE_HIGH);
        c.setGroup(GROUP);
        manager.createNotificationChannel(c);  // keeps what the user chose for one that is there
        return id;
    }

    private void post(JSONObject m) throws JSONException {
        String key = m.getString("key"), app = m.getString("pkg"), name = m.optString("name", app);
        String title = m.optString("title"), subtitle = m.optString("subtitle"), text = m.optString("text");
        if (!subtitle.isEmpty()) text = text.isEmpty() ? subtitle : subtitle + "\n" + text;
        Notification.Builder n = new Notification.Builder(context, channel(app, name, m.optBoolean("quiet") || inFront))
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setLargeIcon(icons.get(app))
                .setSubText(name)
                .setContentTitle(title.isEmpty() ? name : title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setWhen(m.optLong("when")).setShowWhen(true)
                .setAutoCancel(true)
                .setContentIntent(intent(key, "open", "", true, false));
        JSONArray actions = m.optJSONArray("actions");
        for (int i = 0; actions != null && i < actions.length(); i++) {
            JSONObject a = actions.getJSONObject(i);
            boolean input = a.optBoolean("input");
            Notification.Action.Builder b = new Notification.Action.Builder(null, a.getString("title"),
                    intent(key, "action", a.getString("id"), a.optBoolean("front"), input));
            if (input) b.addRemoteInput(new RemoteInput.Builder(REPLY)
                    .setLabel(a.optString("hint").isEmpty() ? a.getString("title") : a.getString("hint")).build());
            n.addAction(b.build());
        }
        manager.notify(PREFIX + key, NOTIFICATION, n.build());
    }

    /** One that shows iOS (front) goes by way of its screen, as Android lets no receiver open one. */
    private PendingIntent intent(String key, String op, String id, boolean front, boolean input) {
        // The data is what tells one press's intent from another's.
        Intent i = new Intent(context, front ? MainActivity.class : Press.class).setAction(PRESS)
                .setData(new Uri.Builder().scheme("idroid").authority(op).appendPath(key).appendPath(id).build());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (!input ? PendingIntent.FLAG_IMMUTABLE : Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        if (!front) return PendingIntent.getBroadcast(context, 0, i, flags);
        return PendingIntent.getActivity(context, 0, i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
    }

    /** A press or tap on one of these notifications (main thread); anything else is left alone. */
    static void pressed(Context c, Intent i) {
        if (i == null || !PRESS.equals(i.getAction()) || i.getData() == null || i.getData().getPathSegments().isEmpty()) return;
        i.setAction(null);  // once, also if its activity is made again
        java.util.List<String> path = i.getData().getPathSegments();
        String key = path.get(0);
        Bundle typed = RemoteInput.getResultsFromIntent(i);
        CharSequence text = typed == null ? null : typed.getCharSequence(REPLY);
        c.getSystemService(NotificationManager.class).cancel(PREFIX + key, NOTIFICATION);  // answered, as iOS does
        NotificationMirror m = running;
        if (m == null) return;
        try {
            JSONObject press = new JSONObject().put("op", i.getData().getAuthority()).put("key", key)
                    .put("id", path.size() > 1 ? path.get(1) : "").put("text", text == null ? "" : text.toString());
            new Thread(() -> m.send(press), "notification press").start();
        } catch (JSONException e) {
            Log.w(TAG, "notification mirror: not sent");
        }
    }

    /** The buttons that leave iOS where it is. */
    public static final class Press extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) { pressed(c, i); }
    }
}
