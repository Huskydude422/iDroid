// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.DisplayCutout;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageButton;

/** Only the button takes touches. The rest of this layer lets them reach the panel. */
final class QuickButton extends FrameLayout {
    static final String ENABLED = "quick-actions-button";
    private final SharedPreferences prefs;
    private final String rightKey, heightKey;
    private final ImageButton button;
    private final int margin, slop;
    private Runnable released;
    private boolean right, tracking, dragging, held;
    private float height, downX, downY;
    private int startX, startY, x, y;

    QuickButton(Context context, SharedPreferences prefs, Drawable background, Runnable show, Runnable home) {
        this(context, prefs, "quick-actions", .55f, background, R.drawable.nav_assist, R.string.nav_title, show, home);
    }

    /** Another such button: name keeps its place apart, height is where it first is, icon may be 0. */
    QuickButton(Context context, SharedPreferences prefs, String name, float height, Drawable background,
            int icon, int description, Runnable show, Runnable home) {
        super(context);
        this.prefs = prefs;
        rightKey = name + "-right";
        heightKey = name + "-height";
        right = prefs.getBoolean(rightKey, true);
        this.height = prefs.getFloat(heightKey, height);
        float density = getResources().getDisplayMetrics().density;
        margin = Math.round(12 * density);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        button = new ImageButton(context);
        button.setBackground(background);
        if (icon != 0) button.setImageResource(icon);
        button.setColorFilter(context.getColor(R.color.text_primary));
        button.setScaleType(ImageButton.ScaleType.CENTER);
        button.setContentDescription(context.getString(description));
        button.setOnClickListener(v -> show.run());
        button.setOnLongClickListener(v -> { home.run(); return true; });
        button.setOnTouchListener(this::touch);
        int size = Math.round(48 * density);
        addView(button, size, size);
    }

    /** Runs when a hold ends, however it does. */
    void onRelease(Runnable released) { this.released = released; }

    private void release() {
        if (!held) return;
        held = false;
        if (released != null) released.run();
    }

    void attach(ViewGroup parent) {
        // 和 iPad 缩放按钮一样，第一指所在的视图接收整组手势，防止第二指抢走触摸。
        parent.setMotionEventSplittingEnabled(false);
        setMotionEventSplittingEnabled(false);
        int fill = ViewGroup.LayoutParams.MATCH_PARENT;
        parent.addView(this, fill, fill);
    }

    @SuppressWarnings("deprecation")
    @Override public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        int l = insets.getStableInsetLeft(), t = insets.getStableInsetTop();
        int r = insets.getStableInsetRight(), b = insets.getStableInsetBottom();
        DisplayCutout cut = Build.VERSION.SDK_INT >= 28 ? insets.getDisplayCutout() : null;
        if (cut != null) {
            l = Math.max(l, cut.getSafeInsetLeft());
            t = Math.max(t, cut.getSafeInsetTop());
            r = Math.max(r, cut.getSafeInsetRight());
            b = Math.max(b, cut.getSafeInsetBottom());
        }
        if (Build.VERSION.SDK_INT >= 29) {
            l = Math.max(l, insets.getSystemGestureInsets().left);
            r = Math.max(r, insets.getSystemGestureInsets().right);
        }
        setPadding(l + margin, t + margin, r + margin, b + margin);
        return insets;
    }

    private int travelX() { return Math.max(0, getWidth() - getPaddingLeft() - getPaddingRight() - button.getMeasuredWidth()); }
    private int travelY() { return Math.max(0, getHeight() - getPaddingTop() - getPaddingBottom() - button.getMeasuredHeight()); }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int left = getPaddingLeft() + (dragging ? Math.min(x, travelX()) : right ? travelX() : 0);
        int top = getPaddingTop() + (dragging ? Math.min(y, travelY()) : Math.round(height * travelY()));
        button.layout(left, top, left + button.getMeasuredWidth(), top + button.getMeasuredHeight());
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible) requestApplyInsets();
        else {
            button.removeCallbacks(hold);
            release();
            tracking = dragging = false;
        }
    }

    private final Runnable hold = this::holdForHome;

    private void holdForHome() {
        if (!tracking || dragging || !isShown()) return;
        tracking = false;  // consume the release, even if the finger moves after the hold
        held = true;
        button.performLongClick();
    }

    @Override protected void onDetachedFromWindow() {
        button.removeCallbacks(hold);
        release();
        super.onDetachedFromWindow();
    }

    private boolean touch(View v, MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            v.removeCallbacks(hold);
            release();
            v.postDelayed(hold, ViewConfiguration.getLongPressTimeout());
            tracking = true;
            dragging = false;
            downX = event.getRawX();
            downY = event.getRawY();
            startX = v.getLeft() - getPaddingLeft();
            startY = v.getTop() - getPaddingTop();
            return true;
        }
        if (!tracking) {
            if (action != MotionEvent.ACTION_MOVE) release();
            return true;
        }
        if (action != MotionEvent.ACTION_MOVE) v.removeCallbacks(hold);
        if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP) {
            // A second finger or Android cancelling the gesture restores the last dock.
            tracking = dragging = false;
            requestLayout();
            return true;
        }
        float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
        if (!dragging && dx * dx + dy * dy > slop * slop) {
            dragging = true;
            v.removeCallbacks(hold);
        }
        if (action == MotionEvent.ACTION_UP) tracking = false;
        if (!dragging) {
            if (!tracking) v.performClick();
            return true;
        }
        x = Math.max(0, Math.min(travelX(), startX + Math.round(dx)));
        y = Math.max(0, Math.min(travelY(), startY + Math.round(dy)));
        if (!tracking) {
            // 只保存停靠侧和相对高度，旋转屏幕或改变分屏大小时重新定位。
            dragging = false;
            if (travelX() > 0) right = x >= travelX() / 2f;
            if (travelY() > 0) height = (float)y / travelY();
            prefs.edit().putBoolean(rightKey, right).putFloat(heightKey, height).apply();
        }
        requestLayout();
        return true;
    }
}
