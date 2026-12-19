// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/**
 * The phone's logical size and the pixels drawn per point, fixed for one boot: the iPhone 14's
 * (390 pt at 3x, 1170 x 2532 by default) or the iPhone XR's (414 pt at 2x, 828 x 1792).
 */
final class PhoneDisplay {
    static final String PREFS = "phone-display", WIDTH = "points", SCALE = "scale";
    static final String PIXEL_PERFECT = "pixel-perfect";
    static final int AUTO = -1;
    // The iPhone XR with the artwork subtype of an iPhone 15 Pro, the height of its screen in
    // pixels, in place of its own 1792: what MobileGestalt's ArtworkDeviceSubType answers.
    // Only with the stock 414 pt at 2x, which ikernel makes a pixel shorter for it: at other
    // sizes iOS 18 draws a red debug bar for the status bar, or takes the wrong scale.
    static final String PRO_SUBTYPE = "iphone-15-pro-subtype";
    static final int SUBTYPE_15_PRO = 2556;
    // 360 pt at 3x is 1080 pixels wide: on the many 1080 x 2340 (19.5:9) phones, such as the
    // Galaxy A56, the tall-screen height below makes it exactly the panel's resolution, so iOS
    // draws no more pixels than the screen has. kernel/identity.cpp accepts the same widths.
    static final int[] WIDTHS = {320, 346, 360, 390, 406, 460, 520};
    // The iPhone XR's iOS 18 lays its status bar out only for the screens of iPhones it knows
    // (a red debug bar elsewhere): at the stock aspect these are the iPhone X's 375 x 812, the
    // iPhone 12's 390 x 844, the XR's own 414 x 896 and the iPhone 12 Pro Max's 428 x 926.
    // Its layout does not grow on tall phones, for the same reason. kernel/identity.cpp accepts
    // these too.
    static final int[] XR_WIDTHS = {375, 390, 414, 428};
    private final int shortSide, longSide;
    /** Whether this is the iPhone XR's display, whose stock layout is 414 pt at 2x. */
    final boolean xr;
    final int requestedWidth, points, quality, scale, width, height;

    // (Device.XR is passed as `xr`: this class compiles without Android, for PhoneDisplayTest.)

    /** The device's own settings: each iPhone keeps its display apart, as its root is apart. */
    static String prefs(boolean xr) {
        return xr ? PREFS + "-xr" : PREFS;
    }

    /** The device's stock width in points, before any choice: 414 on the XR, else 390. */
    static int stockPoints(boolean xr) {
        return xr ? 414 : 390;
    }

    /** The device's stock backing scale: 2 on the XR, else 3. */
    static int stockScale(boolean xr) {
        return xr ? 2 : 3;
    }

    /** The widths the device offers. */
    static int[] widths(boolean xr) {
        return xr ? XR_WIDTHS : WIDTHS;
    }

    PhoneDisplay(int requested, int quality) {
        this(requested, quality, false);
    }

    PhoneDisplay(int requested, int quality, boolean saving) {
        this(requested, quality, saving, 0, 0);
    }

    PhoneDisplay(int requested, int quality, boolean saving, int shortSide, int longSide) {
        this(requested, quality, saving, shortSide, longSide, false);
    }

    PhoneDisplay(int requested, int quality, boolean saving, int shortSide, int longSide, boolean xr) {
        this.shortSide = shortSide;
        this.longSide = longSide;
        this.xr = xr;
        int stockScale = stockScale(xr);
        this.quality = quality == AUTO || quality == 2 || quality == 3 ? quality : stockScale;
        // Automatic is the stock scale, and 2x in Battery Saver.
        scale = this.quality == AUTO ? (saving ? 2 : stockScale) : this.quality;
        // (The XR offers no Auto width: its layouts are only those of XR_WIDTHS.)
        if (requested == AUTO && !xr) {
            requestedWidth = AUTO;
            points = autoPoints(shortSide, longSide, scale);
        } else {
            int valid = stockPoints(xr);
            for (int w : widths(xr)) if (w == requested) valid = w;
            requestedWidth = valid;
            points = valid;
        }
        width = points * scale;
        // Round in points first so both backing scales have the same layout and even pixels.
        // Extend the iPhone layout on tall phones, up to 21:9. Keep the stock
        // layout on tablets, foldable inner displays and unusually long screens, and always on
        // the XR (XR_WIDTHS).
        float ratio = shortSide > 0 && !xr ? (float) longSide / shortSide : 0;
        if (ratio < 844f / 390 || ratio > 21f / 9) ratio = 844f / 390;
        height = 2 * Math.round(points * ratio / 2) * scale;
    }

    /** How an Auto width choice relates to the host panel's physical dimensions. */
    enum AutoFit { NATIVE, FITS, MIN_WIDTH, FALLBACK }

    /**
     * Picks the largest stock-or-smaller width (<= 390 pt) whose rendered pixels fit within the
     * host panel's short side so iOS does not supersample above the physical screen (e.g. 360 pt
     * -> 1080x2340@3 on 1080p phones instead of 1170x2538@3). When no supported width fits at the
     * selected scale (e.g. 720p at 3x), falls back to the smallest supported width (320 pt) while
     * preserving the caller's quality choice; {@link #autoFit()} identifies that fallback.
     * Falls back to 390 pt when panel dimensions are unknown or non-phone aspect (tablets / foldables).
     */
    static int autoPoints(int shortSide, int longSide, int scale) {
        if (!phoneAspect(shortSide, longSide) || scale <= 0) return 390;
        int best = WIDTHS[0];
        for (int w : WIDTHS) {
            if (w <= 390 && w * scale <= shortSide) best = w;
        }
        return best;
    }

    private static boolean phoneAspect(int shortSide, int longSide) {
        if (shortSide <= 0 || longSide <= 0) return false;
        float ratio = (float) longSide / shortSide;
        return ratio >= 844f / 390 && ratio <= 21f / 9;
    }

    String spec() { return mode() + "@" + scale; }

    /** Snap an initial contact at the host rim to the corresponding edge of a 1:1 frame. */
    static float snapToHostRim(float y, int hostHeight, float top, float bottom, float band) {
        if (y >= hostHeight - band) return bottom;
        if (y <= band) return top;
        return y;
    }

    PhoneDisplay effective(java.util.List<String> args) {
        boolean panel = false;
        boolean seen = false;
        String spec = null;
        // Read options as kernel/main.cpp does: up to the guest executable, each with its
        // values. A value that looks like an option (--only --panel) is not one.
        for (int i = 0; i < args.size(); ) {
            String option = args.get(i++);
            if (option == null || !option.startsWith("-")) break;
            int width = BootStats.optionWidth(option);
            if (width == 1) continue;
            if (i + width - 1 > args.size()) {
                if ("--phone-display".equals(option)) throw new IllegalArgumentException("Invalid --phone-display");
                break;
            }
            if (width > 2) {
                i += width - 1;
                continue;
            }
            String value = args.get(i++);
            if ("--panel".equals(option)) panel = true;
            else if ("--phone-display".equals(option)) {
                seen = true;
                spec = value;
            }
        }
        if (!seen) return panel ? null : standard() ? null : this;
        for (int w : widths(xr)) for (int s = 2; s <= 3; s++) {
            PhoneDisplay candidate = new PhoneDisplay(w, s, false, 0, 0, xr);
            if (candidate.spec().equals(spec)) return candidate;
            candidate = new PhoneDisplay(w, s, false, shortSide, longSide, xr);
            if (candidate.spec().equals(spec)) return candidate;
        }
        throw new IllegalArgumentException("Invalid --phone-display");
    }

    // MobileGestalt saves the scale from /chosen across boots, even when the panel
    // has changed. Drop just its generated cache before launchd starts any clients.
    static boolean refreshScale(java.io.File root, int previous, int scale) {
        if (previous == scale) return true;
        java.io.File cache = new java.io.File(root, "private/var/containers/Shared/SystemGroup/"
                + "systemgroup.com.apple.mobilegestaltcache/Library/Caches/com.apple.MobileGestalt.plist");
        return cache.delete() || !cache.exists();
    }

    /** Whether this is the device's own screen, which needs no --phone-display. */
    boolean standard() { return xr ? width == 828 && height == 1792 : width == 1170 && height == 2532; }

    /** Whether the iPhone's resolution is the host panel's, in portrait (the view may still scale it). */
    boolean nativeFit() { return shortSide > 0 && width == shortSide && height == longSide; }

    /**
     * Classifies how an Auto width relates to the host panel: exact 1:1 native fit, fitting inside
     * both physical dimensions, falling back to the smallest supported width (320 pt) because no
     * supported width fits a phone panel at the chosen scale, or falling back to stock 390 pt for
     * unknown or non-phone aspect panels.
     */
    AutoFit autoFit() {
        if (nativeFit()) return AutoFit.NATIVE;
        if (shortSide > 0 && longSide > 0 && width <= shortSide && height <= longSide) {
            return AutoFit.FITS;
        }
        if (phoneAspect(shortSide, longSide) && points == WIDTHS[0]) {
            return AutoFit.MIN_WIDTH;
        }
        return AutoFit.FALLBACK;
    }
    String mode() { return width + "x" + height; }
}
