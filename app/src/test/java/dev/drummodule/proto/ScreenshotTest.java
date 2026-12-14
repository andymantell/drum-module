package dev.drummodule.proto;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;

import dev.drummodule.testing.ShadowNativeEngine;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertTrue;

/**
 * Renders each screen of the app to PNG with Robolectric's native graphics, so
 * the look can be checked without a phone. The engine is stubbed
 * (ShadowNativeEngine). Output: app/build/screenshots/*.png.
 * Run: gradle :app:testDebugUnitTest --tests '*ScreenshotTest*'
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "w400dp-h870dp-xxhdpi", shadows = ShadowNativeEngine.class,
        instrumentedPackages = "dev.drummodule.proto")
public class ScreenshotTest {
    private final File outDir = new File("build/screenshots");

    @Test
    public void renderScreens() throws Exception {
        outDir.mkdirs();
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity a = c.get();
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS);
        shot(a, "1-play");

        // A MIDI hit on the snare (no mapping: pad note 38 plays kit note 38).
        ShadowNativeEngine.hits = 1;
        ShadowNativeEngine.note = 38;
        ShadowNativeEngine.vel = 96;
        ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
        shot(a, "2-play-snare-hit");

        // Play-along sheet (a dialog window of its own).
        Field f = MainActivity.class.getDeclaredField("playAlong");
        f.setAccessible(true);
        PlayAlongPanel pa = (PlayAlongPanel) f.get(a);
        pa.openSheet();
        ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
        shotView(pa.sheetDialog().getWindow().getDecorView(), "2b-play-along-sheet");
        pa.sheetDialog().dismiss();

        call(a, "showTab", 1);
        shot(a, "3-kits");
        call(a, "showKitsPage", 1);
        shot(a, "3b-kits-store");
        call(a, "showKitsPage", 0);
        call(a, "showTab", 2);
        shot(a, "4-fx");
        call(a, "showTab", 3);
        shot(a, "5-click");
        call(a, "showTab", 4);
        call(a, "showSetupPage", 0);
        shot(a, "6-setup");
        call(a, "showSetupPage", 1);
        shot(a, "7-setup-mapping");
        call(a, "showSetupPage", 2);
        shot(a, "8-setup-learn");
        call(a, "showSetupPage", 3);
        shot(a, "9-setup-advanced");

        // Velocity check: a soft-to-hard run on the snare (pad note 38) that
        // starts too loud and maxes out at 127.
        call(a, "showSetupPage", 4);
        shot(a, "14-setup-velocity-empty");
        int[] run = { 44, 52, 58, 63, 71, 77, 86, 92, 104, 118, 127, 127 };
        for (int v : run) ShadowNativeEngine.velocityHits.add((long) (38 << 16 | v << 8 | v));
        ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS);
        shot(a, "15-setup-velocity-run");
        Field pages = MainActivity.class.getDeclaredField("tabPages");
        pages.setAccessible(true);
        View setup = ((View[]) pages.get(a))[4];
        setup.scrollTo(0, a.getResources().getDisplayMetrics().heightPixels * 2 / 3);
        ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
        shot(a, "16-setup-velocity-assessment");
        setup.scrollTo(0, 100000);
        ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
        shot(a, "17-setup-velocity-scaling");

        // Hi-hat pedal: a kit whose open hi-hat (46) has three CC4 zones, the
        // pedal three-quarters down, a few bow hits and a foot chick.
        ShadowNativeEngine.pedalZones.put(46, new int[] { 0 << 8 | 31, 32 << 8 | 63, 64 << 8 | 127 });
        ShadowNativeEngine.ccValues[4] = 96;
        ShadowNativeEngine.hiHat = new int[] { 96, 96, 64, 0 };
        call(a, "showSetupPage", 5);
        int[][] hh = { { 46, 10 }, { 46, 22 }, { 46, 50 }, { 46, 70 }, { 46, 120 }, { 46, 124 }, { 44, 127 } };
        for (int[] h : hh)
            ShadowNativeEngine.velocityHits.add((long) h[1] << 24 | (long) (h[0] << 16 | 90 << 8 | 90));
        ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS);
        shot(a, "18-setup-hihat");

        // Calibrated: a pedal on CC4 that runs 118 (open) down to 12 (closed), closed from 100.
        Field hs = MainActivity.class.getDeclaredField("hiHatSettings");
        hs.setAccessible(true);
        HiHatSettings s = (HiHatSettings) hs.get(a);
        s.cc = 4;
        s.openRaw = 118;
        s.closedRaw = 12;
        s.closedFrom = 100;
        s.curve = HiHatSettings.CURVE_LATE;
        ShadowNativeEngine.ccValues[4] = 30;
        ShadowNativeEngine.hiHat = new int[] { 30, s.map(30), 100, 0 };
        call(a, "showSetupPage", 5);
        ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS);
        shot(a, "19-setup-hihat-calibrated");
        setup.scrollTo(0, 100000);
        ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
        shot(a, "20-setup-hihat-foot");
        c.pause().stop().destroy();
    }

    /** Kit loading display and greyed-out pads (a kit with no tom 1, like Big Rusty). */
    @Test
    public void renderKitLoading() throws Exception {
        outDir.mkdirs();
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity a = c.get();
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS);
        File dir = new File(a.getExternalFilesDir("kits"), "Big Rusty Drums/Programs");
        dir.mkdirs();
        File kit = new File(dir, "big_rusty.sfz");
        try (FileOutputStream o = new FileOutputStream(kit)) {
            o.write("<region> key=36 sample=k.wav\n".getBytes());
        }
        invoke(a, "refreshKits");
        invoke(a, "showKitLoading", kit);
        ShadowLooper.idleMainLooper(1300, TimeUnit.MILLISECONDS);
        shot(a, "10-play-loading");
        call(a, "showTab", 1);
        shot(a, "11-kits-loading");
        call(a, "showTab", 0);

        // Loaded: the notes the real Big Rusty basic e-kit has regions on
        // (listed with host-built sfizz f9336e5), as an imported kit with no
        // note map: no 48, so tom 1 greys out. (Installed from the store, its
        // note map sends tom 1 to 47 and it stays lit.)
        boolean[] keys = new boolean[128];
        for (int n : new int[] { 34, 36, 37, 38, 39, 40, 42, 43, 44, 45, 46, 47, 49, 50, 51, 52, 53, 54, 55, 56, 58 })
            keys[n] = true;
        ShadowNativeEngine.keys = keys;
        Field f = MainActivity.class.getDeclaredField("loadedKitPath");
        f.setAccessible(true);
        f.set(a, kit.getAbsolutePath());
        invoke(a, "showKitLoaded", kit, null);
        ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
        shot(a, "12-play-loaded-greyed");
        // A failed load leaves the engine with no kit: nothing can play.
        ShadowNativeEngine.keys = new boolean[128];
        f.set(a, null);
        invoke(a, "showKitLoaded", kit, "sfizz could not load the file");
        ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
        shot(a, "13-play-load-failed");
        ShadowNativeEngine.keys = new boolean[128];
        c.pause().stop().destroy();
    }

    private static void invoke(MainActivity a, String name, Object... args) throws Exception {
        for (Method m : MainActivity.class.getDeclaredMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                m.setAccessible(true);
                m.invoke(a, args);
                return;
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static void call(MainActivity a, String name, int arg) throws Exception {
        Method m = MainActivity.class.getDeclaredMethod(name, int.class);
        m.setAccessible(true);
        m.invoke(a, arg);
        ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
    }

    private void shot(MainActivity a, String name) throws Exception {
        View root = a.getWindow().getDecorView();
        int w = root.getWidth(), h = root.getHeight();
        assertTrue("window has no size", w > 0 && h > 0);
        // Tall enough to show a whole scrolling page.
        View content = a.findViewById(android.R.id.content);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(b));
        try (FileOutputStream out = new FileOutputStream(new File(outDir, name + ".png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    private void shotView(View v, String name) throws Exception {
        int w = v.getWidth(), h = v.getHeight();
        assertTrue("view has no size", w > 0 && h > 0);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.eraseColor(0xFF8A8986); // stands in for the dimmed screen behind
        v.draw(new Canvas(b));
        try (FileOutputStream out = new FileOutputStream(new File(outDir, name + ".png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
