// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Asks at the app's start which of the installed devices to boot, before one does. Only where
 * there is a choice: opened from the launcher, nothing running, two devices or more installed.
 * What opens the app for something else (an IPA, a notification, Settings' own switch) goes to
 * the device it already is. Settings, Device turns it off, and so does the page itself.
 */
public final class DevicePicker extends Activity {
    private static final String PREF = "ask_device";

    private Ui ui;
    private LinearLayout body;
    private boolean starting;  // a device was chosen: Kernel.switchTo takes a moment

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("panel", MODE_PRIVATE);
    }

    static boolean enabled(Context c) {
        return prefs(c).getBoolean(PREF, true);
    }

    static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean(PREF, on).apply();
    }

    /** Whether the app, opened by this intent, asks first. */
    static boolean wanted(Context c, Intent intent) {
        if (!Intent.ACTION_MAIN.equals(intent.getAction()) || !intent.hasCategory(Intent.CATEGORY_LAUNCHER)) return false;
        if (!enabled(c) || DownloadService.running() || Kernel.present(c)) return false;
        int installed = 0;
        for (Device d : Device.listed()) if (d.installed(c)) ++installed;
        return installed > 1;
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(AppLanguage.wrap(ThemePrefs.wrap(base)));
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = new Ui(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        root.setPadding(ui.dp(24), ui.dp(32), ui.dp(24), ui.dp(16));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(android.view.Gravity.CENTER_VERTICAL);
        scroll.addView(body);
        ui.column(body);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        ImmersiveMode.attach(this, root);
        render(null);
    }

    /** The page, or, once a device was chosen, that it starts. */
    private void render(Device chosen) {
        body.removeAllViews();
        TextView title = ui.label(body, getString(R.string.picker_title), 28, ui.textPrimary);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        TextView detail = ui.label(body, chosen == null ? getString(R.string.picker_body)
                : getString(R.string.picker_starting, chosen.name), 16, ui.textSecondary);
        detail.setPadding(0, ui.dp(4), 0, ui.dp(8));
        Device last = Device.current(this);
        LinearLayout devices = ui.card(body, null);
        for (Device d : Device.listed()) {
            if (!d.installed(this)) continue;
            ui.row(devices, d.name, d == last ? getString(R.string.picker_last, d.system, d.version)
                    : d.system + " " + d.version, v -> start(d));
        }
        LinearLayout ask = ui.card(body, null);
        ui.switchRow(ask, getString(R.string.picker_setting), getString(R.string.picker_setting_detail), enabled(this),
                (button, checked) -> setEnabled(this, checked));
        if (chosen != null) {
            devices.setAlpha(0.5f);
            ask.setAlpha(0.5f);
        }
    }

    private void start(Device d) {
        if (starting) return;
        starting = true;
        render(d);
        final Context app = getApplicationContext();
        new Thread(() -> {
            if (d != Device.current(app)) Kernel.switchTo(app, d);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                // No launcher category: the app opens as the device, without asking again.
                startActivity(new Intent(app, MainActivity.class));
                finish();
            });
        }, "start device").start();
    }
}
