// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

public final class PhoneDisplayTest {
    public static void main(String[] args) throws Exception {
        java.nio.file.Path root = java.nio.file.Files.createTempDirectory("phone-scale");
        java.nio.file.Path cache = root.resolve("private/var/containers/Shared/SystemGroup/"
                + "systemgroup.com.apple.mobilegestaltcache/Library/Caches/com.apple.MobileGestalt.plist");
        try {
            java.nio.file.Files.createDirectories(cache.getParent());
            for (int from : new int[]{0, 2, 3}) for (int to : new int[]{2, 3}) {
                java.nio.file.Files.write(cache, new byte[]{1});
                if (!PhoneDisplay.refreshScale(root.toFile(), from, to)
                        || java.nio.file.Files.exists(cache) != (from == to))
                    throw new AssertionError(from + " -> " + to);
            }
        } finally {
            for (java.nio.file.Path p = cache; p.startsWith(root); p = p.getParent())
                java.nio.file.Files.deleteIfExists(p);
        }
        if (!new PhoneDisplay(-1, 0).standard()) throw new AssertionError();
        if (!new PhoneDisplay(390, 3).mode().equals("1170x2532")) throw new AssertionError();
        if (!new PhoneDisplay(390, 2).mode().equals("780x1688")) throw new AssertionError();
        PhoneDisplay tall = new PhoneDisplay(390, 3, false, 1200, 2670);
        if (!tall.spec().equals("1170x2604@3") || tall.standard()) throw new AssertionError(tall.spec());
        if (!new PhoneDisplay(390, 3, true, 1200, 2670).spec().equals(tall.spec()))
            throw new AssertionError("manual 3x in saver");
        if (!tall.effective(java.util.Arrays.asList("--phone-display", tall.spec())).spec().equals(tall.spec()))
            throw new AssertionError("tall override");
        // Option-like values and program arguments are not options.
        if (!tall.effective(java.util.Arrays.asList("--only", "--panel")).spec().equals(tall.spec()))
            throw new AssertionError("value --panel");
        if (!tall.effective(java.util.Arrays.asList("--only", "--phone-display", "/bin/example")).spec().equals(tall.spec()))
            throw new AssertionError("value --phone-display");
        if (!tall.effective(java.util.Arrays.asList("/bin/example", "--phone-display", "780x1688@2")).spec().equals(tall.spec()))
            throw new AssertionError("program argument");
        if (!new PhoneDisplay(390, 3, false, 1600, 2400).standard()) throw new AssertionError("tablet fallback");
        if (!new PhoneDisplay(406, 3).spec().equals("1218x2634@3")) throw new AssertionError();
        if (!new PhoneDisplay(406, 2).spec().equals("812x1756@2")) throw new AssertionError();
        if (!new PhoneDisplay(406, 3, false, 1220, 2712).spec().equals("1218x2706@3"))
            throw new AssertionError("406 pt on a tall phone");
        // A 1080 x 2340 panel (Galaxy A56 / S25): 360 pt at 3x is its own pixels, 390 pt draws more.
        PhoneDisplay a56 = new PhoneDisplay(360, 3, false, 1080, 2340);
        if (!a56.spec().equals("1080x2340@3") || !a56.nativeFit()) throw new AssertionError(a56.spec());
        PhoneDisplay a56Auto = new PhoneDisplay(PhoneDisplay.AUTO, 3, false, 1080, 2340);
        if (a56Auto.requestedWidth != PhoneDisplay.AUTO || !a56Auto.spec().equals("1080x2340@3")
                || !a56Auto.nativeFit() || a56Auto.autoFit() != PhoneDisplay.AutoFit.NATIVE)
            throw new AssertionError(a56Auto.spec());
        PhoneDisplay fhd20x9Auto = new PhoneDisplay(PhoneDisplay.AUTO, 3, false, 1080, 2400);
        if (!fhd20x9Auto.spec().equals("1080x2400@3") || !fhd20x9Auto.nativeFit()
                || fhd20x9Auto.autoFit() != PhoneDisplay.AutoFit.NATIVE)
            throw new AssertionError(fhd20x9Auto.spec());
        PhoneDisplay qhdAuto = new PhoneDisplay(PhoneDisplay.AUTO, 3, false, 1440, 3120);
        if (!qhdAuto.spec().equals("1170x2538@3") || qhdAuto.autoFit() != PhoneDisplay.AutoFit.FITS)
            throw new AssertionError(qhdAuto.spec());
        PhoneDisplay hdAuto2x = new PhoneDisplay(PhoneDisplay.AUTO, 2, false, 720, 1600);
        if (!hdAuto2x.spec().equals("720x1600@2") || !hdAuto2x.nativeFit()
                || hdAuto2x.autoFit() != PhoneDisplay.AutoFit.NATIVE)
            throw new AssertionError(hdAuto2x.spec());
        // No supported width fits 720p at 3x: preserve 3x quality, fall back to 320 pt (MIN_WIDTH).
        PhoneDisplay hdAuto3x = new PhoneDisplay(PhoneDisplay.AUTO, 3, false, 720, 1600);
        if (hdAuto3x.points != 320 || hdAuto3x.scale != 3 || !hdAuto3x.spec().equals("960x2136@3")
                || hdAuto3x.nativeFit() || hdAuto3x.autoFit() != PhoneDisplay.AutoFit.MIN_WIDTH)
            throw new AssertionError(hdAuto3x.spec());
        // Auto width + Auto quality: 3x normally (360 pt on 1080p), 2x under Battery Saver (390 pt).
        PhoneDisplay autoBothNormal = new PhoneDisplay(PhoneDisplay.AUTO, PhoneDisplay.AUTO, false, 1080, 2340);
        if (autoBothNormal.quality != PhoneDisplay.AUTO || !autoBothNormal.spec().equals("1080x2340@3")
                || autoBothNormal.autoFit() != PhoneDisplay.AutoFit.NATIVE)
            throw new AssertionError(autoBothNormal.spec());
        PhoneDisplay autoBothSaver = new PhoneDisplay(PhoneDisplay.AUTO, PhoneDisplay.AUTO, true, 1080, 2340);
        if (autoBothSaver.quality != PhoneDisplay.AUTO || !autoBothSaver.spec().equals("780x1692@2")
                || autoBothSaver.autoFit() != PhoneDisplay.AutoFit.FITS)
            throw new AssertionError(autoBothSaver.spec());
        // Stock aspect-ratio fallback below 844/390 (e.g. 1080x2280): uses 390 pt neutral FALLBACK, not MIN_WIDTH.
        PhoneDisplay shortAspectAuto = new PhoneDisplay(PhoneDisplay.AUTO, 3, false, 1080, 2280);
        if (shortAspectAuto.points != 390 || !shortAspectAuto.standard()
                || shortAspectAuto.autoFit() != PhoneDisplay.AutoFit.FALLBACK)
            throw new AssertionError(shortAspectAuto.spec() + " " + shortAspectAuto.autoFit());
        // Tablet (1600x2400): 1170x2532 exceeds height 2400, so it is FALLBACK, not FITS.
        PhoneDisplay tabletAuto = new PhoneDisplay(PhoneDisplay.AUTO, 3, false, 1600, 2400);
        if (!tabletAuto.standard() || tabletAuto.autoFit() != PhoneDisplay.AutoFit.FALLBACK)
            throw new AssertionError(tabletAuto.spec() + " " + tabletAuto.autoFit());
        // Unknown panel dimensions (0x0): neutral FALLBACK.
        PhoneDisplay unknownAuto = new PhoneDisplay(PhoneDisplay.AUTO, 3, false, 0, 0);
        if (!unknownAuto.standard() || unknownAuto.autoFit() != PhoneDisplay.AutoFit.FALLBACK)
            throw new AssertionError(unknownAuto.spec() + " " + unknownAuto.autoFit());
        PhoneDisplay a56Stock = new PhoneDisplay(390, 3, false, 1080, 2340);
        if (!a56Stock.spec().equals("1170x2538@3") || a56Stock.nativeFit()) throw new AssertionError(a56Stock.spec());
        if (new PhoneDisplay(360, 3).nativeFit()) throw new AssertionError("no panel, no native fit");
        // ikernel refuses a --phone-display width it does not know, and iOS does not boot: these
        // are the widths kernel/identity.cpp accepts and tests/host/identitytest.cpp checks.
        if (!java.util.Arrays.equals(PhoneDisplay.WIDTHS, new int[] {320, 346, 360, 390, 406, 460, 520})
                || !java.util.Arrays.equals(PhoneDisplay.XR_WIDTHS, new int[] {375, 390, 414, 428}))
            throw new AssertionError("PhoneDisplay.WIDTHS changed: change kernel/identity.cpp too");
        checkNativeRim();
        checkXr();
        checkSe();
        PhoneDisplay stock = new PhoneDisplay(390, 3);
        if (stock.effective(java.util.Collections.emptyList()) != null) throw new AssertionError();
        if (!stock.effective(java.util.Arrays.asList("--phone-display", stock.spec(),
                "--phone-display", "780x1688@2")).mode().equals("780x1688")) throw new AssertionError();
        try {
            stock.effective(java.util.Arrays.asList("--phone-display", "123x456@2"));
            throw new AssertionError();
        } catch (IllegalArgumentException expected) { }
        for (int w : PhoneDisplay.WIDTHS) {
            for (int side : new int[]{2600, 2670, 2800, 2801}) {
                PhoneDisplay other = new PhoneDisplay(w, 3, false, 1200, side);
                PhoneDisplay base = new PhoneDisplay(390, 3, false, 1200, side);
                if (!base.effective(java.util.Arrays.asList("--phone-display", other.spec())).spec().equals(other.spec()))
                    throw new AssertionError(other.spec());
                if (side > 2800 && !other.spec().equals(new PhoneDisplay(w, 3).spec()))
                    throw new AssertionError("above 21:9");
            }
            PhoneDisplay fast = new PhoneDisplay(w, 2), full = new PhoneDisplay(w, 3);
            if (fast.height * 3 != full.height * 2 || fast.width * 3 != full.width * 2
                    || full.height % 2 != 0 || full.width % 2 != 0) throw new AssertionError(w);
            for (boolean saving : new boolean[]{false, true}) {
                PhoneDisplay auto = new PhoneDisplay(w, PhoneDisplay.AUTO, saving);
                if (auto.quality != PhoneDisplay.AUTO || !auto.spec().equals((saving ? fast : full).spec()))
                    throw new AssertionError(auto.spec());
                if (!new PhoneDisplay(w, 3, saving).spec().equals(full.spec())
                        || !new PhoneDisplay(w, 2, saving).spec().equals(fast.spec()))
                    throw new AssertionError("manual");
                if (auto.effective(java.util.Arrays.asList("--panel", "1170x2532@460")) != null)
                    throw new AssertionError("explicit panel");
                PhoneDisplay forced = saving ? full : fast;
                if (!auto.effective(java.util.Arrays.asList("--phone-display", forced.spec()))
                        .spec().equals(forced.spec())) throw new AssertionError("override");
                if ((auto.effective(java.util.Collections.emptyList()) == null) != (w == 390 && !saving))
                    throw new AssertionError("standard");
            }
            for (PhoneDisplay p : new PhoneDisplay[]{fast, full})
                System.out.println(p.mode() + "@" + p.scale);
        }
    }

    /** The iPhone XR's display: 414 pt at 2x by default, which needs no --phone-display. */
    private static void checkXr() {
        PhoneDisplay stock = new PhoneDisplay(-1, 0, false, 0, 0, PhoneDisplay.Model.XR);
        if (stock.points != 414 || stock.scale != 2 || !stock.spec().equals("828x1792@2") || !stock.standard())
            throw new AssertionError("XR stock " + stock.spec());
        if (stock.effective(java.util.Collections.emptyList()) != null) throw new AssertionError("XR stock is no override");
        if (new PhoneDisplay(390, 3, false, 0, 0, PhoneDisplay.Model.XR).standard()) throw new AssertionError("the 14's screen is not the XR's");
        if (new PhoneDisplay(414, 2).standard()) throw new AssertionError("the XR's screen is not the 14's");
        PhoneDisplay auto = new PhoneDisplay(414, PhoneDisplay.AUTO, false, 0, 0, PhoneDisplay.Model.XR);
        if (auto.scale != 2) throw new AssertionError("XR automatic is its own 2x");
        // Every width it offers is an iPhone's screen, which iOS 18 has a status bar for.
        String[] screens = {"750x1624@2", "780x1688@2", "828x1792@2", "856x1852@2",
                "1125x2436@3", "1170x2532@3", "1242x2688@3", "1284x2778@3"};
        int n = 0;
        for (int s = 2; s <= 3; s++) for (int w : PhoneDisplay.XR_WIDTHS) {
            PhoneDisplay d = new PhoneDisplay(w, s, false, 1268, 2756, PhoneDisplay.Model.XR);
            if (!d.spec().equals(screens[n++])) throw new AssertionError(d.spec());
            if (!stock.effective(java.util.Arrays.asList("--phone-display", d.spec())).xr)
                throw new AssertionError("an override keeps the device");
        }
        // The 14's widths are not the XR's: an unknown one falls back to the XR's own.
        if (new PhoneDisplay(360, 2, false, 0, 0, PhoneDisplay.Model.XR).points != 414) throw new AssertionError("XR fallback");
        // On a tall panel the XR's layout stays an iPhone's.
        PhoneDisplay tall = new PhoneDisplay(414, 2, false, 1220, 2712, PhoneDisplay.Model.XR);
        if (!tall.spec().equals("828x1792@2") || !tall.standard()) throw new AssertionError(tall.spec());
        if (!PhoneDisplay.prefs(PhoneDisplay.Model.XR).equals("phone-display-xr")
                || !PhoneDisplay.prefs(PhoneDisplay.Model.IPHONE_14).equals("phone-display")
                || !PhoneDisplay.prefs(PhoneDisplay.Model.SE).equals("phone-display-se"))
            throw new AssertionError("settings apart");
        if (PhoneDisplay.stockPoints(PhoneDisplay.Model.XR) != 414 || PhoneDisplay.stockScale(PhoneDisplay.Model.XR) != 2
                || PhoneDisplay.stockPoints(PhoneDisplay.Model.IPHONE_14) != 390
                || PhoneDisplay.stockScale(PhoneDisplay.Model.IPHONE_14) != 3)
            throw new AssertionError("stock sizes");
    }

    /**
     * The first iPhone SE's display: 320 pt at 2x, as tall as the phone's screen is for that
     * width (as the iPhone 14's), from 844:390 to 21:9.
     */
    private static void checkSe() {
        PhoneDisplay.Model se = PhoneDisplay.Model.SE;
        PhoneDisplay tall = new PhoneDisplay(-1, 0, false, 1268, 2756, se);
        if (tall.points != 320 || tall.scale != 2 || !tall.spec().equals("640x1392@2") || tall.standard()
                || tall.xr || tall.model != se)
            throw new AssertionError("SE on a 1268 x 2756 phone " + tall.spec());
        PhoneDisplay passed = tall.effective(java.util.Collections.emptyList());
        if (passed == null || !passed.spec().equals("640x1392@2"))
            throw new AssertionError("the SE's tall screen is passed to ikernel");
        if (!new PhoneDisplay(320, 2, false, 1080, 1920, se).spec().equals("640x1384@2"))
            throw new AssertionError("SE on a 16:9 phone: no shorter than 844:390");
        if (!new PhoneDisplay(320, 2, false, 1080, 2400, se).spec().equals("640x1424@2"))
            throw new AssertionError("SE on a 20:9 phone");
        if (new PhoneDisplay(390, PhoneDisplay.AUTO, false, 1080, 2340, se).points != 320)
            throw new AssertionError("SE has its one width");
        if (new PhoneDisplay(320, 2).standard() || new PhoneDisplay(414, 2, false, 0, 0, PhoneDisplay.Model.XR)
                .effective(java.util.Collections.emptyList()) != null)
            throw new AssertionError("the SE's screen is no other iPhone's");
        if (PhoneDisplay.stockPoints(se) != 320 || PhoneDisplay.stockScale(se) != 2
                || !java.util.Arrays.equals(PhoneDisplay.widths(se), new int[] {320}))
            throw new AssertionError("SE stock sizes");
        if (PhoneDisplay.SUBTYPE_X != 2436) throw new AssertionError("the iPhone X's subtype");
    }

    private static void checkNativeRim() {
        float band = 5f / 25.4f * 500;
        // A centered 780 x 1688 frame in a 1440 x 3120 host at 500 dpi.
        if (PhoneDisplay.snapToHostRim(806, 3120, 716, 2404, band) != 806
                || PhoneDisplay.snapToHostRim(2314, 3120, 716, 2404, band) != 2314)
            throw new AssertionError("taps inside the frame keep their positions");
        if (PhoneDisplay.snapToHostRim(50, 3120, 716, 2404, band) != 716
                || PhoneDisplay.snapToHostRim(3060, 3120, 716, 2404, band) != 2404)
            throw new AssertionError("touches at the host rim reach the frame edge");
        if (PhoneDisplay.snapToHostRim(2613, 2712, 3, 2709, band) != 2613)
            throw new AssertionError("the band starts at the host edge with thin black bars");
    }
}
