// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/**
 * The phone's logical size and the pixels drawn per point, fixed for one boot: the iPhone 14's
 * (390 pt at 3x, 1170 x 2532 by default), the iPhone XR's (414 pt at 2x, 828 x 1792) or the
 * first iPhone SE's (320 pt at 2x, 640 x 1136).
 */
final class PhoneDisplay {
    static final String PREFS = "phone-display", WIDTH = "points", SCALE = "scale";
    static final String PIXEL_PERFECT = "pixel-perfect", IMMERSIVE = "immersive";
    static final float TALL_MAX = 5f / 2;
    static final int AUTO = -1, IPHONE_14 = -2;
    // The artwork subtype (Subtype) the iPhone XR, or the iPad with an iPhone's interface, has.
    // PRO_SUBTYPE is the XR's switch before there was a choice: on, it was the iPhone 15 Pro's.
    static final String SUBTYPE = "artwork-subtype", PRO_SUBTYPE = "iphone-15-pro-subtype";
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
    // The first iPhone SE's iOS 15 has its own screen alone, 320 x 568 at 2x: the width the
    // home screen, the keyboard and the apps of a 4-inch iPhone are laid out for.
    static final int[] SE_WIDTHS = {320};
    // The first iPhone SE with an iPhone X's artwork subtype (the height of its screen in
    // pixels): iOS 15 then gives it the home indicator and the swipes of an iPhone with no home
    // button, the one way to go home or switch apps without a button. On by default.
    static final String X_SUBTYPE = "iphone-x-subtype";
    static final int SUBTYPE_X = 2436;

    // The iPad of the 6th generation as an iPhone: iOS then gives it an iPhone's interface, on the
    // screen of its Subtype. Off, it has its own screen.
    static final String PHONE_INTERFACE = "iphone-interface";
    static final int[] PAD6_WIDTHS = {375, 390, 414, 428};

    /**
     * The iPhones whose artwork subtype (the height of the screen in pixels, what MobileGestalt's
     * ArtworkDeviceSubType answers) another device can have, each with the screen that goes with it.
     * They are those UIKit, SpringBoard and the status bar of iOS 17 and 18 know. The status bar
     * around a notch is chosen by the screen's width in pixels and the notch's size, so an iPhone
     * with a notch comes with its own screen. The one around a Dynamic Island suits any width: it
     * comes with the iPhone XR's screen (414 pt at 2x), which has fewer pixels to draw and is the
     * scale of the XR's and the iPad's pictures. ikernel makes that one a pixel shorter, so that
     * iOS does not take it for an XR's (a red debug bar in place of the status bar). The iPhone 12
     * mini and 13 mini (2340) are not here: their screens show a picture drawn for another size.
     */
    enum Subtype {
        XR(1792, 414, 2, false, 17, "iPhone XR, 11"),
        IPHONE_15_PRO(2556, 414, 2, true, 17, "iPhone 14 Pro, 15, 15 Pro, 16"),
        IPHONE_15_PRO_MAX(2796, 414, 2, true, 17, "iPhone 14 Pro Max, 15 Plus, 15 Pro Max, 16 Plus"),
        IPHONE_16_PRO(2622, 414, 2, true, 18, "iPhone 16 Pro"),
        IPHONE_16_PRO_MAX(2868, 414, 2, true, 18, "iPhone 16 Pro Max"),
        IPHONE_X(2436, 375, 3, false, 17, "iPhone X, XS, 11 Pro"),
        IPHONE_XS_MAX(2688, 414, 3, false, 17, "iPhone XS Max, 11 Pro Max"),
        IPHONE_12(2532, 390, 3, false, 17, "iPhone 12, 12 Pro, 13, 13 Pro, 14"),
        IPHONE_12_PRO_MAX(2778, 428, 3, false, 17, "iPhone 12 Pro Max, 13 Pro Max, 14 Plus");

        final int number, points, scale, since;
        final boolean island;
        final String phones;

        Subtype(int number, int points, int scale, boolean island, int since, String phones) {
            this.number = number;
            this.points = points;
            this.scale = scale;
            this.island = island;
            this.since = since;
            this.phones = phones;
        }

        /** Those the device's system knows: iOS 18 on the iPhone XR, iPadOS 17 on the iPad; none for another device. */
        static Subtype[] offered(Model m) {
            int ios = m == Model.XR ? 18 : m == Model.PAD6 ? 17 : 0;
            java.util.List<Subtype> known = new java.util.ArrayList<>();
            for (Subtype s : values()) if (s.since <= ios) known.add(s);
            return known.toArray(new Subtype[0]);
        }

        /** The one of a saved number (0: never chosen), or the device's default: the XR's own, or the switch's before; the iPad's the iPhone 15 Pro's. */
        static Subtype chosen(Model m, int number, boolean proSwitch) {
            for (Subtype s : offered(m)) if (s.number == number) return s;
            return m == Model.XR ? proSwitch ? IPHONE_15_PRO : XR : m == Model.PAD6 ? IPHONE_15_PRO : null;
        }
    }

    // The iPad of the 6th generation as an iPad: its own width (768 pt at 2x), and the height that
    // gives its screen the shape of this one, so that iPadOS fills it. Never shorter than its own
    // 1024 pt, for a tablet's screen, nor longer than 21:9.
    static final int PAD6_WIDTH = 1536, PAD6_HEIGHT = 2048, PAD6_PPI = 264;

    static int[] padPanel(int shortSide, int longSide) {
        if (shortSide <= 0 || longSide <= 0) return new int[] {PAD6_WIDTH, PAD6_HEIGHT};
        float ratio = Math.min((float) longSide / shortSide, 21f / 9);
        return new int[] {PAD6_WIDTH, Math.max(PAD6_HEIGHT, 4 * Math.round(PAD6_WIDTH * ratio / 4))};
    }

    /** The iPhone whose display this is. (Device passes its own: this class compiles without Android, for PhoneDisplayTest.) */
    enum Model {
        // stock points, stock scale, stock height in points, the settings' suffix
        IPHONE_14(390, 3, 844, ""), XR(414, 2, 896, "-xr"), SE(320, 2, 568, "-se"),
        // The iPad of the 6th generation with an iPhone's interface.
        PAD6(414, 2, 896, "-pad6");

        final int points, scale, height;
        final String suffix;

        Model(int points, int scale, int height, String suffix) {
            this.points = points;
            this.scale = scale;
            this.height = height;
            this.suffix = suffix;
        }
    }

    private final int shortSide, longSide, usableHeight;
    /** The iPhone whose display this is. */
    final Model model;
    /** Whether this is the iPhone XR's display, whose stock layout is 414 pt at 2x. */
    final boolean xr;
    private final boolean fillTall;
    final int requestedWidth, points, quality, scale, width, height;

    /** The device's own settings: each iPhone keeps its display apart, as its root is apart. */
    static String prefs(Model m) {
        return PREFS + m.suffix;
    }

    /** The device's stock width in points, before any choice: 414 on the XR, 320 on the SE, else 390. */
    static int stockPoints(Model m) {
        return m.points;
    }

    /** The device's stock backing scale: 2 on the XR and the SE, else 3. */
    static int stockScale(Model m) {
        return m.scale;
    }

    /** The widths the device offers. */
    static int[] widths(Model m) {
        return m == Model.XR ? XR_WIDTHS : m == Model.SE ? SE_WIDTHS : m == Model.PAD6 ? PAD6_WIDTHS : WIDTHS;
    }

    PhoneDisplay(int requested, int quality) {
        this(requested, quality, false);
    }

    PhoneDisplay(int requested, int quality, boolean saving) {
        this(requested, quality, saving, 0, 0);
    }

    PhoneDisplay(int requested, int quality, boolean saving, int shortSide, int longSide) {
        this(requested, quality, saving, shortSide, longSide, 0, false, Model.IPHONE_14);
    }

    PhoneDisplay(int requested, int quality, boolean saving, int shortSide, int longSide, int navigation) {
        this(requested, quality, saving, shortSide, longSide, navigation, false);
    }

    PhoneDisplay(int requested, int quality, boolean saving, int shortSide, int longSide,
                 int navigation, boolean fillTall) {
        this(requested, quality, saving, shortSide, longSide, navigation, fillTall, Model.IPHONE_14);
    }

    PhoneDisplay(int requested, int quality, boolean saving, int shortSide, int longSide, Model model) {
        this(requested, quality, saving, shortSide, longSide, 0, false, model);
    }

    /** Immersive (fillTall) is the iPhone 14's: iOS 18 and 15 know only their own screens' shapes. */
    PhoneDisplay(int requested, int quality, boolean saving, int shortSide, int longSide,
                 int navigation, boolean immersive, Model model) {
        boolean fillTall = immersive && model == Model.IPHONE_14;
        this.shortSide = shortSide;
        this.longSide = longSide;
        this.fillTall = fillTall;
        // Keep Auto's width tied to the physical panel. Only the tall-screen extension
        // uses the room left by MainActivity.aboveNavigationBar, down to the stock aspect.
        // Immersive still subtracts that inset when the panel is taller than 22.5:9, then
        // the ceiling is applied to the usable ratio.
        usableHeight = navigationRoom(shortSide, longSide, navigation, fillTall)
                ? longSide - navigation : longSide;
        this.model = model;
        this.xr = model == Model.XR;
        boolean own = model == Model.IPHONE_14;  // the one whose layout follows the host's screen
        int stockScale = stockScale(model);
        this.quality = quality == AUTO || quality == 2 || quality == 3 ? quality : stockScale;
        // Automatic is the stock scale, and 2x in Battery Saver.
        scale = this.quality == AUTO ? (saving ? 2 : stockScale) : this.quality;
        // (The XR and the SE offer no Auto width: their layouts are only those of their widths.)
        if (requested == IPHONE_14 && own) {
            // Some apps estimate keyboard height from a table of known screen sizes.
            // A 390 pt width alone can still be taller than the iPhone 14 (#3834).
            requestedWidth = IPHONE_14;
            points = 390;
        } else if (requested == AUTO && own) {
            requestedWidth = AUTO;
            points = autoPoints(shortSide, longSide, scale, fillTall);
        } else {
            int valid = stockPoints(model);
            for (int w : widths(model)) if (w == requested) valid = w;
            requestedWidth = valid;
            points = valid;
        }
        width = points * scale;
        // Round in points first so both backing scales have the same layout and even pixels.
        // Extend the iPhone layout on tall phones, up to 21:9, or 22.5:9 when Immersive is on.
        // Keep the stock layout on tablets, foldable inner displays and unusually long screens,
        // and always on the XR, whose iOS 18 lays its status bar out only for screens it knows.
        // The SE's 4-inch screen (16:9) would fill a phone's with wide bars above and below: its
        // iOS 15 takes a taller one as the iPhone 14's does, with the X's artwork subtype or without.
        boolean tall = own || model == Model.SE;
        float ratio = shortSide > 0 && tall ? (float) usableHeight / shortSide : 0;
        if (!tall) ratio = (float) model.height / model.points;
        else if (fillTall && ratio > 21f / 9) ratio = Math.min(ratio, TALL_MAX);
        else if (ratio < 844f / 390 || ratio > 21f / 9) ratio = 844f / 390;
        // The iPhone 14 preset stays 390 × 844 pt even when Immersive would extend the layout.
        height = (requestedWidth == IPHONE_14 ? 844 : 2 * Math.round(points * ratio / 2)) * scale;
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
        return autoPoints(shortSide, longSide, scale, false);
    }

    static int autoPoints(int shortSide, int longSide, int scale, boolean fillTall) {
        if (!phoneAspect(shortSide, longSide, fillTall) || scale <= 0) return 390;
        int best = WIDTHS[0];
        for (int w : WIDTHS) {
            if (w <= 390 && w * scale <= shortSide) best = w;
        }
        return best;
    }

    private static boolean phoneAspect(int shortSide, int longSide, boolean fillTall) {
        if (shortSide <= 0 || longSide <= 0) return false;
        float ratio = (float) longSide / shortSide;
        return ratio >= 844f / 390 && ratio <= (fillTall ? TALL_MAX : 21f / 9);
    }

    /** The gesture bar sits in a phone-shaped panel whose layout can use the space above it.
     * Immersive includes a panel above {@link #TALL_MAX}; the ceiling is applied after the inset. */
    private static boolean navigationRoom(int shortSide, int longSide, int navigation, boolean fillTall) {
        if (shortSide <= 0 || navigation <= 0 || navigation >= longSide) return false;
        float ratio = (float) longSide / shortSide;
        if (ratio < 844f / 390) return false;
        return fillTall || ratio <= 21f / 9;
    }

    /**
     * The camera hole in the middle of the panel's top edge as "centre,width,height" in the
     * guest's points, the centre from the top; or null: there is none, or a picture of this shape
     * does not reach the panel's top edge. The hole and the panel are in the same pixels, turned
     * by `turns` quarters (Display.getRotation); `navigation` of them at the panel's bottom edge
     * are Android's bar. A hole that reaches the edge is a drop, or reported up to it: the
     * camera is the round end of it.
     */
    static String cameraHole(int width, int height, int scale, int navigation, int turns,
            int panelWidth, int panelHeight, float left, float top, float right, float bottom) {
        if (turns > 0) {
            return cameraHole(width, height, scale, navigation, turns - 1, panelHeight, panelWidth,
                    panelHeight - bottom, left, panelHeight - top, right);
        }
        if (width <= 0 || height <= 0 || scale <= 0 || panelWidth <= 0 || panelHeight <= panelWidth) return null;
        // PanelView fits the picture into the area above the bar, in the middle of it.
        int area = panelHeight - navigation;
        if (area <= 0) return null;
        float ratio = Math.min((float) panelWidth / width, (float) area / height);
        float point = scale * ratio;
        // Heights are even in points: up to two of them stay black; a phone above a navigation bar
        // may leave at most the same seam on the sides. Pillarboxed tablets and foldables stay stock.
        if (area - height * ratio > 2 * point || panelWidth - width * ratio > 2 * point) return null;
        float across = right - left;
        if (top <= 0) top = Math.max(0, bottom - across);
        if (across <= 0 || across > panelWidth * 0.3f || bottom <= top
                || bottom > panelHeight * 0.08f
                // The guest puts the island in the middle: it still covers a hole two points off.
                || Math.abs((left + right) / 2 - panelWidth / 2f) > 2 * point) return null;
        return String.format(java.util.Locale.ROOT, "%.2f,%.2f,%.2f",
                (top + bottom) / 2 / point, across / point, (bottom - top) / point);
    }

    String spec() { return mode() + "@" + scale; }

    /** Below the stock aspect the kernel cannot reduce the guest height any further.
     * Fill a remaining seam of at most one stock point per side above the navigation bar. */
    static boolean navigationSeam(int width, int height, float fittedWidth) {
        return width > 0 && height > width && height < width * (844f / 390)
                && fittedWidth < width && (width - fittedWidth) * 0.5f <= width / 390f;
    }

    /** View pixels to drawing pixels on one axis, including a surface still at its old size. */
    static float surfaceScale(int view, int surface) {
        return view > 0 && surface > 0 && view != surface ? (float) surface / view : 1f;
    }

    /** Snap an initial contact at the host rim to the corresponding edge of a 1:1 frame. */
    static float snapToHostRim(float y, int hostHeight, float top, float bottom, float band) {
        if (y >= hostHeight - band) return bottom;
        if (y <= band) return top;
        return y;
    }

    private static final class Args {
        boolean panel, display;
        String spec;
    }

    private static Args scan(java.util.List<String> args) {
        Args found = new Args();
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
            if ("--panel".equals(option)) found.panel = true;
            else if ("--phone-display".equals(option)) {
                found.display = true;
                found.spec = value;
            }
        }
        return found;
    }

    /** Whether args gives the screen's size as --panel, which leaves no PhoneDisplay to know it by. */
    static boolean panel(java.util.List<String> args) {
        return scan(args).panel;
    }

    /** Whether args carries a real --phone-display option before the guest executable. */
    static boolean overrides(java.util.List<String> args) {
        return scan(args).display;
    }

    PhoneDisplay effective(java.util.List<String> args) {
        Args found = scan(args);
        if (!found.display) return found.panel ? null : standard() ? null : this;
        for (int w : widths(model)) for (int s = 2; s <= 3; s++) {
            PhoneDisplay candidate = new PhoneDisplay(w, s, false, 0, 0, model);
            if (candidate.spec().equals(found.spec)) return candidate;
            candidate = new PhoneDisplay(w, s, false, shortSide, longSide, model);
            if (candidate.spec().equals(found.spec)) return candidate;
            if (fillTall) {
                candidate = new PhoneDisplay(w, s, false, shortSide, longSide, 0, true, model);
                if (candidate.spec().equals(found.spec)) return candidate;
            }
            if (usableHeight != longSide) {
                candidate = new PhoneDisplay(w, s, false, shortSide, longSide, longSide - usableHeight, false, model);
                if (candidate.spec().equals(found.spec)) return candidate;
                if (fillTall) {
                    candidate = new PhoneDisplay(w, s, false, shortSide, longSide,
                            longSide - usableHeight, true, model);
                    if (candidate.spec().equals(found.spec)) return candidate;
                }
            }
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

    /** Whether this is the device's own screen, which needs no --phone-display (an iPad's never is one of these). */
    boolean standard() {
        return model != Model.PAD6 && width == model.points * model.scale && height == model.height * model.scale;
    }

    /** Whether the iPhone's resolution matches the available portrait area. */
    boolean nativeFit() { return shortSide > 0 && width == shortSide && height == usableHeight; }

    /**
     * Classifies how an Auto width relates to the host panel: exact 1:1 native fit, fitting inside
     * the available portrait area, falling back to the smallest supported width (320 pt) because no
     * supported width fits a phone panel at the chosen scale, or falling back to stock 390 pt for
     * unknown or non-phone aspect panels. The generic fallback also covers a stock aspect
     * taller than the available area above the navigation bar.
     */
    AutoFit autoFit() {
        if (!phoneAspect(shortSide, longSide, fillTall)) return AutoFit.FALLBACK;
        if (nativeFit()) return AutoFit.NATIVE;
        if (shortSide > 0 && usableHeight > 0 && width <= shortSide && height <= usableHeight) {
            return AutoFit.FITS;
        }
        // phoneAspect above already applied the Immersive ceiling, so the smallest width on a
        // narrow panel between 21:9 and 22.5:9 is still the smallest-width case.
        if (points == WIDTHS[0]) return AutoFit.MIN_WIDTH;
        return AutoFit.FALLBACK;
    }
    String mode() { return width + "x" + height; }
}
