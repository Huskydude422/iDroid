// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import android.view.View;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * The iPhone's side button as a floating one over its screen: a tap locks iOS or wakes it, a
 * hold holds it down, which is how an iPhone opens Siri. iDroid sets iOS never to lock (SBDontLockEver, tools/fwprep/data.go), which
 * also takes the lock from the side button, so the switch lifts that at the next start of iOS.
 */
final class LockButton {
    /** The "panel" preferences' key of the switch. */
    static final String ENABLED = "lock-button";
    private static final String PREFERENCES = "private/var/Managed Preferences/mobile/com.apple.springboard.plist";
    private static final String MARK = "<!-- iDroid's lock button -->";
    private static final long ANSWER_MS = 1500;

    private final MainActivity activity;
    private final PanelView panel;
    private final SharedPreferences prefs;
    private final SharedPreferences.OnSharedPreferenceChangeListener changed = (p, key) -> {
        if (ENABLED.equals(key)) update();
    };
    private QuickButton button;
    private boolean active;

    LockButton(MainActivity activity, PanelView panel) {
        this.activity = activity;
        this.panel = panel;
        prefs = activity.getSharedPreferences("panel", Context.MODE_PRIVATE);
    }

    void setActive(boolean active) {
        this.active = active;
        if (active) prefs.registerOnSharedPreferenceChangeListener(changed);
        else prefs.unregisterOnSharedPreferenceChangeListener(changed);
        update();
    }

    private void update() {
        boolean show = active && prefs.getBoolean(ENABLED, false);
        if (show && button == null) {
            button = new QuickButton(activity, prefs, ENABLED, .35f, activity.getDrawable(R.drawable.lock_button),
                    0, R.string.lock_button_press, this::press, () -> panel.sideButton(true));
            button.onRelease(() -> panel.sideButton(false));
            button.attach(activity.findViewById(android.R.id.content));
        }
        if (button != null) button.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void press() {
        boolean on = panel.isPanelOn();
        if (!panel.sideButton()) return;
        if (on) button.postDelayed(() -> {
            // iOS was started with the lock still taken from it.
            if (active && panel.isPanelOn() && !allowed(activity))
                Toast.makeText(activity, R.string.lock_button_restart, Toast.LENGTH_LONG).show();
        }, ANSWER_MS);
    }

    /** Whether the running iOS was started with its lock: install leaves the mark. */
    private static boolean allowed(Context c) {
        return c.getSharedPreferences("panel", Context.MODE_PRIVATE).getBoolean(ENABLED + "-applied", false);
    }

    /**
     * Before iOS starts: gives it its lock where the switch is on, and takes it again where an
     * earlier start of this app gave it. A file anything else wrote is left as it is while the
     * switch is off.
     */
    static void install(Context c, File root) {
        SharedPreferences prefs = c.getSharedPreferences("panel", Context.MODE_PRIVATE);
        boolean on = prefs.getBoolean(ENABLED, false);
        File file = new File(root, PREFERENCES);
        try {
            String had = file.exists() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1) : "";
            String want = preferences(on);
            if ((on || had.contains(MARK)) && !had.equals(want)) {
                File dir = file.getParentFile(), fresh = new File(file.getPath() + ".new");
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("no " + dir);
                try (FileOutputStream out = new FileOutputStream(fresh)) {
                    out.write(want.getBytes(StandardCharsets.ISO_8859_1));
                }
                fresh.setReadable(true, false);
                if (!fresh.renameTo(file)) throw new IOException("cannot put " + file + " in place");
            }
            prefs.edit().putBoolean(ENABLED + "-applied", on).apply();
        } catch (IOException e) {
            Log.w("iDroid", "cannot set whether iOS locks", e);
        }
    }

    /** What `fwprep data` writes there (tools/fwprep/data.go), with the lock or without. */
    static String preferences(boolean lock) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + MARK + "\n<plist version=\"1.0\">\n<dict>\n\t<key>SBDisallowGlassTime</key>\n\t<true/>\n"
                + "\t<key>SBDontLockEver</key>\n\t<" + !lock + "/>\n</dict>\n</plist>\n";
    }
}
