// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.ActivityOptions;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Android's notifications, for the iPhone's Notification Center: while Settings' switch is on
 * and Android has granted access, each goes to idroid-notify in iOS (guest/notify) over a
 * socket in the root, which only this app can reach. Each Android app is a notification source
 * of its own there, with its name and icon: a bundle this class puts beside the firmware's in
 * /System/Library/UserNotifications/Bundles, which iOS looks up when the app first notifies.
 *
 * A notification's buttons go along, and one pressed in iOS is pressed here, with the text typed
 * for one that takes a reply.
 *
 * What notifications say goes to that socket and nowhere else: no log, no file.
 */
public final class NotificationRelay extends NotificationListenerService {
    private static final String TAG = "iDroid";
    /** The "panel" preferences' key of the switch. */
    static final String ENABLED = "notification-relay";
    private static final String SOCKET = "private/var/mobile/Library/idroid-notify.sock";
    private static final String SOURCES = "System/Library/UserNotifications/Bundles";
    /** usernotificationsd takes a source from there only with com.apple. in front. */
    private static final String PREFIX = "com.apple.idroid.";
    private static final long RETRY_MS = 5000;
    private static final int ICON = 120;

    // All on the worker thread, but for worker itself (the main thread's).
    private HandlerThread thread;
    private volatile Handler worker;
    private HostSocket socket;
    private OutputStream out;
    private File root;
    private final Map<String, String> shown = new HashMap<>();  // what iOS was last told, by key
    private final Map<String, Notification.Action[]> buttons = new HashMap<>();  // those iOS shows, by key
    private final Map<String, StatusBarNotification> summaries = new HashMap<>();  // shown ones, by group
    private final Set<String> sources = new HashSet<>();        // made on this connection

    private final Runnable connect = this::connect;
    private final SharedPreferences.OnSharedPreferenceChangeListener changed = (p, key) -> {
        Handler h = worker;
        if (!ENABLED.equals(key) || h == null) return;
        h.removeCallbacks(connect);
        h.post(enabled(this) ? connect : this::leave);
    };

    static boolean enabled(Context c) {
        return c.getSharedPreferences("panel", Context.MODE_PRIVATE).getBoolean(ENABLED, false);
    }

    /** Whether Android lets this read notifications (its own settings page grants that). */
    static boolean granted(Context c) {
        String all = android.provider.Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        if (all == null) return false;
        ComponentName self = new ComponentName(c, NotificationRelay.class);
        for (String one : all.split(":"))
            if (self.equals(ComponentName.unflattenFromString(one))) return true;
        return false;
    }

    @Override public void onListenerConnected() {
        if (worker != null) return;
        thread = new HandlerThread("notification relay");
        thread.start();
        worker = new Handler(thread.getLooper());
        getSharedPreferences("panel", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(changed);
        worker.post(connect);
    }

    @Override public void onListenerDisconnected() { stop(); }

    @Override public void onDestroy() {
        stop();
        super.onDestroy();
    }

    private void stop() {
        if (worker == null) return;
        getSharedPreferences("panel", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(changed);
        worker.removeCallbacksAndMessages(null);
        worker.post(this::leave);
        worker = null;
        thread.quitSafely();
    }

    @Override public void onNotificationPosted(StatusBarNotification n, RankingMap ranking) {
        Handler h = worker;
        if (h == null || !enabled(this)) return;
        boolean quiet = quiet(n, ranking);
        h.post(() -> {
            if (out != null) post(n, quiet);
            else connect();  // which sends this one with the others
        });
    }

    @Override public void onNotificationRemoved(StatusBarNotification n) {
        Handler h = worker;
        if (h != null) h.post(() -> remove(n));
    }

    // ---- the connection ------------------------------------------------------------------------

    private void connect() {
        if (out != null || !enabled(this) || !Device.current(this).companion()) return;
        root = new File(Kernel.home(this), "root");
        try {
            socket = HostSocket.connect(new File(root, SOCKET));
            out = socket.getOutputStream();
        } catch (IOException | RuntimeException e) {
            close();
            // iOS is still starting; or it is off, and the next notification tries again.
            if (Kernel.started()) retry();
            return;
        }
        Log.i(TAG, "notification relay: connected to iOS");
        HostSocket from = socket;
        Thread reader = new Thread(() -> listen(from), "notification buttons");
        reader.setDaemon(true);
        reader.start();
        // What an earlier connection left there may be gone here since.
        String[] names = new File(root, SOURCES).list((dir, name) -> name.startsWith(PREFIX) && name.endsWith(".bundle"));
        if (names != null)
            for (String name : names) send("clear", name.substring(0, name.length() - ".bundle".length()), null, null);
        StatusBarNotification[] active;
        try {
            active = getActiveNotifications();
        } catch (RuntimeException e) {  // the listener was just disconnected
            return;
        }
        if (active != null) for (StatusBarNotification n : active) post(n, true);
    }

    private void retry() {
        Handler h = worker;
        if (h == null) return;
        h.removeCallbacks(connect);
        h.postDelayed(connect, RETRY_MS);
    }

    /** Takes what was relayed out of iOS again, and ends the connection. */
    private void leave() {
        for (String source : new HashSet<>(sources)) send("clear", source, null, null);
        close();
    }

    private void close() {
        shown.clear();
        buttons.clear();
        summaries.clear();
        sources.clear();
        out = null;
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) { }
            socket = null;
        }
    }

    private void send(String op, String source, String key, JSONObject more) {
        if (out == null) return;
        try {
            JSONObject m = more != null ? more : new JSONObject();
            m.put("op", op).put("pkg", source);
            if (key != null) m.put("key", key);
            out.write((m + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {  // iOS ended
            close();
            retry();
        } catch (JSONException e) {
            Log.w(TAG, "notification relay: not sent");
        }
    }

    // ---- notifications -------------------------------------------------------------------------

    private void remove(StatusBarNotification n) {
        buttons.remove(n.getKey());
        if (shown.remove(n.getKey()) != null) send("remove", PREFIX + n.getPackageName(), n.getKey(), null);
    }

    private void post(StatusBarNotification n, boolean quiet) {
        Notification note = n.getNotification();
        // iDroid's own would only say that iOS is running.
        if (out == null || n.getPackageName().equals(getPackageName())) return;
        ApplicationInfo app = application(n);
        String name = app == null ? n.getPackageName() : String.valueOf(getPackageManager().getApplicationLabel(app));
        String title = text(note, Notification.EXTRA_TITLE), body = body(note);
        // A group's summary stands for the notifications in it, which come by themselves: shown
        // only for as long as it is alone.
        if ((note.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
            if (hasMembers(n)) return;
            summaries.put(n.getGroupKey(), n);
        } else if (n.isGroup()) {
            StatusBarNotification summary = summaries.remove(n.getGroupKey());
            if (summary != null) remove(summary);
        }
        if (title.isEmpty() && body.isEmpty()) body = n.getPackageName();
        if (title.isEmpty()) title = name;
        String sub = text(note, Notification.EXTRA_SUB_TEXT);
        // Progress and timers post again and again: only other words are news.
        Notification.Action[] actions = note.actions == null ? new Notification.Action[0] : note.actions;
        JSONArray offered = offered(actions);
        String words = title + '\0' + sub + '\0' + body + '\0' + offered;
        buttons.put(n.getKey(), actions);  // also with the same words: their intents may be new
        String before = shown.put(n.getKey(), words);
        if (words.equals(before)) return;
        boolean again = before != null
                && (note.flags & (Notification.FLAG_ONLY_ALERT_ONCE | Notification.FLAG_ONGOING_EVENT)) != 0;
        String source = PREFIX + n.getPackageName();
        if (!sources.contains(source)) {
            if (!source(source, name, app)) {
                shown.remove(n.getKey());
                return;
            }
            sources.add(source);
        }
        try {
            send("post", source, n.getKey(), new JSONObject().put("title", title).put("subtitle", sub)
                    .put("text", body).put("when", n.getPostTime()).put("quiet", quiet || again)
                    .put("actions", offered));
        } catch (JSONException e) {
            Log.w(TAG, "notification relay: not sent");
        }
    }

    // ---- buttons -------------------------------------------------------------------------------

    /** The reply field of a button, or null: the first that takes text of one's own. */
    private static RemoteInput field(Notification.Action a) {
        if (a.getRemoteInputs() != null)
            for (RemoteInput input : a.getRemoteInputs()) if (input.getAllowFreeFormInput()) return input;
        return null;
    }

    /** The answers of a button that takes nothing else, each of which is a button in iOS; or null. */
    private static CharSequence[] answers(Notification.Action a) {
        if (a.getRemoteInputs() != null && field(a) == null)
            for (RemoteInput input : a.getRemoteInputs())
                if (input.getChoices() != null && input.getChoices().length > 0) return input.getChoices();
        return null;
    }

    private static JSONArray offered(Notification.Action[] actions) {
        JSONArray all = new JSONArray();
        try {
            for (int i = 0; i < actions.length; i++) {
                Notification.Action a = actions[i];
                if (a == null || a.actionIntent == null || a.title == null || a.title.toString().trim().isEmpty()) continue;
                boolean auth = Build.VERSION.SDK_INT >= 31 && a.isAuthenticationRequired();
                CharSequence[] answers = answers(a);
                if (answers != null) {
                    for (int j = 0; j < answers.length; j++)
                        all.put(new JSONObject().put("id", i + "." + j).put("title", String.valueOf(answers[j])).put("auth", auth));
                    continue;
                }
                RemoteInput field = field(a);
                JSONObject one = new JSONObject().put("id", String.valueOf(i)).put("title", a.title.toString().trim()).put("auth", auth);
                if (field != null) one.put("input", true).put("hint", field.getLabel() == null ? "" : field.getLabel().toString());
                all.put(one);
            }
        } catch (JSONException e) {
            Log.w(TAG, "notification relay: buttons left out");
        }
        return all;
    }

    /** Reads what iOS tells of buttons until the connection ends. */
    private void listen(HostSocket from) {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(from.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) {
                JSONObject m;
                try {
                    m = new JSONObject(line);
                } catch (JSONException e) {
                    continue;
                }
                Handler h = worker;
                if (h != null && "action".equals(m.optString("op")))
                    h.post(() -> press(m.optString("key"), m.optString("id"), m.optString("text")));
            }
        } catch (IOException ignored) {
            // iOS ended, or the switch is off.
        }
        Handler h = worker;
        if (h == null) return;
        h.post(() -> {
            if (socket != from) return;
            close();
            retry();
        });
    }

    private void press(String key, String id, String typed) {
        Notification.Action[] actions = buttons.get(key);
        // iOS takes a notification away once a button is pressed: what its app posts next is to
        // be shown again, whatever it says.
        if (actions == null) return;
        shown.put(key, "");
        try {
            String[] at = id.split("\\.");
            Notification.Action a = actions[Integer.parseInt(at[0])];
            Intent fill = null;
            if (a.getRemoteInputs() != null && a.getRemoteInputs().length > 0) {
                RemoteInput field = field(a);
                CharSequence[] answers = answers(a);
                CharSequence text = at.length > 1 && answers != null ? answers[Integer.parseInt(at[1])] : typed;
                Bundle results = new Bundle();
                for (RemoteInput input : a.getRemoteInputs())
                    if (field != null ? input == field : input.getChoices() == answers) results.putCharSequence(input.getResultKey(), text);
                fill = new Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                RemoteInput.addResultsToIntent(a.getRemoteInputs(), fill, results);
                if (Build.VERSION.SDK_INT >= 28)
                    RemoteInput.setResultsSource(fill, field != null ? RemoteInput.SOURCE_FREE_FORM_INPUT : RemoteInput.SOURCE_CHOICE);
            }
            a.actionIntent.send(this, 0, fill, null, null, null, startsActivities());
            Log.i(TAG, "notification relay: a button was pressed");
        } catch (PendingIntent.CanceledException | RuntimeException e) {
            Log.w(TAG, "notification relay: the button did nothing: " + e.getClass().getSimpleName());
        }
    }

    /** A button may open its app, as it does from Android's own shade. */
    @SuppressWarnings("deprecation")
    private static Bundle startsActivities() {
        if (Build.VERSION.SDK_INT < 34) return null;
        return ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
    }

    private boolean hasMembers(StatusBarNotification summary) {
        try {
            for (StatusBarNotification n : getActiveNotifications())
                if ((n.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) == 0
                        && summary.getGroupKey().equals(n.getGroupKey())) return true;
        } catch (RuntimeException e) {
            // Disconnected just now.
        }
        return false;
    }

    /** One that makes no sound here makes no banner there: it goes to Notification Center only. */
    private static boolean quiet(StatusBarNotification n, RankingMap map) {
        Ranking r = new Ranking();
        return map != null && map.getRanking(n.getKey(), r)
                && (r.getImportance() < android.app.NotificationManager.IMPORTANCE_DEFAULT || !r.matchesInterruptionFilter());
    }

    private static String text(Notification n, String key) {
        CharSequence s = n.extras == null ? null : n.extras.getCharSequence(key);
        return s == null ? "" : s.toString().trim();
    }

    private static String body(Notification n) {
        String big = text(n, Notification.EXTRA_BIG_TEXT);
        if (!big.isEmpty()) return big;
        String s = text(n, Notification.EXTRA_TEXT);
        if (!s.isEmpty()) return s;
        CharSequence[] lines = n.extras == null ? null : n.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines != null && lines.length > 0) return android.text.TextUtils.join("\n", lines).trim();
        return n.tickerText == null ? "" : n.tickerText.toString().trim();
    }

    /** The app that posted it: carried in the notification, as Android hides most packages from others. */
    @SuppressWarnings("deprecation")
    private ApplicationInfo application(StatusBarNotification n) {
        android.os.Bundle extras = n.getNotification().extras;
        Object carried = extras == null ? null : extras.getParcelable("android.appInfo");
        if (carried instanceof ApplicationInfo && n.getPackageName().equals(((ApplicationInfo)carried).packageName))
            return (ApplicationInfo)carried;
        try {
            return getPackageManager().getApplicationInfo(n.getPackageName(), 0);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    // ---- an app's source in iOS ----------------------------------------------------------------

    private boolean source(String source, String name, ApplicationInfo app) {
        if (!source.matches("[A-Za-z0-9._]+")) return false;
        File dir = new File(new File(root, SOURCES), source + ".bundle");
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot make it");
            // For everyone in iOS: icons are drawn by a program of another user there.
            if (!dir.setReadable(true, false) || !dir.setExecutable(true, false)) throw new IOException("cannot open it");
            // The icon first: iOS reads both once the description is there.
            byte[] icon = app == null ? null : icon(getPackageManager().getApplicationIcon(app));
            if (icon != null) put(new File(dir, "Icon@2x.png"), icon);
            put(new File(dir, "Info.plist"), info(source, name, icon != null).getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "notification relay: no source for " + source, e);
            return false;
        }
    }

    private static void put(File file, byte[] content) throws IOException {
        if (file.length() == content.length && Arrays.equals(java.nio.file.Files.readAllBytes(file.toPath()), content)
                && file.setReadable(true, false)) return;
        File fresh = new File(file.getPath() + ".new");
        try (FileOutputStream to = new FileOutputStream(fresh)) { to.write(content); }
        if (!fresh.setReadable(true, false) || !fresh.renameTo(file)) throw new IOException("cannot put " + file.getName() + " in place");
    }

    static String info(String source, String name, boolean icon) {
        String n = xml(name);
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\">\n<dict>\n"
                + "<key>CFBundleIdentifier</key><string>" + source + "</string>\n"
                + "<key>CFBundleName</key><string>" + n + "</string>\n"
                + "<key>CFBundleDisplayName</key><string>" + n + "</string>\n"
                + "<key>CFBundleInfoDictionaryVersion</key><string>6.0</string>\n"
                + "<key>CFBundlePackageType</key><string>BNDL</string>\n"
                + "<key>CFBundleShortVersionString</key><string>1.0</string>\n"
                + "<key>CFBundleVersion</key><string>1</string>\n"
                + "<key>UNUserNotificationCenter</key>\n<dict>\n"
                + "<key>UNDefaultSettings</key>\n<dict><key>UNSettingAlerts</key><true/><key>UNSettingLockScreen</key><true/>"
                + "<key>UNSettingNotificationCenter</key><true/><key>UNSettingSounds</key><true/></dict>\n"
                + (icon ? "<key>UNNotificationIcons</key>\n<dict><key>UNNotificationIconDefault</key><string>Icon</string>"
                        + "<key>UNNotificationIconSettings</key><string>Icon</string></dict>\n" : "")
                + "<key>UNSuppressUserAuthorizationPrompt</key><true/>\n"
                + "<key>UNDaemonShouldReceiveBackgroundResponses</key><true/>\n"
                + "<key>UNAllowUnlimitedContentBody</key><true/>\n</dict>\n</dict>\n</plist>\n";
    }

    /** Text for an XML element, without the characters XML 1.0 has no way to write. */
    static String xml(String s) {
        StringBuilder b = new StringBuilder();
        s.codePoints().forEach(c -> {
            if (c == '&') b.append("&amp;");
            else if (c == '<') b.append("&lt;");
            else if (c == '>') b.append("&gt;");
            else if (c >= 0x20 && !(c >= 0xD800 && c <= 0xDFFF) && c != 0xFFFE && c != 0xFFFF) b.appendCodePoint(c);
        });
        return b.toString();
    }

    /** A full square, which iOS rounds itself: an adaptive icon's layers without Android's mask. */
    private static byte[] icon(Drawable d) {
        Bitmap bitmap = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(Color.WHITE);
        if (d instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable a = (AdaptiveIconDrawable)d;
            int out = Math.round(ICON * AdaptiveIconDrawable.getExtraInsetFraction());
            for (Drawable layer : new Drawable[] {a.getBackground(), a.getForeground()}) {
                if (layer == null) continue;
                layer.setBounds(-out, -out, ICON + out, ICON + out);
                layer.draw(canvas);
            }
        } else {
            d.setBounds(0, 0, ICON, ICON);
            d.draw(canvas);
        }
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, png);
        bitmap.recycle();
        return png.toByteArray();
    }
}
