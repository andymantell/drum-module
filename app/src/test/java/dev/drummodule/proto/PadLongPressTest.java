package dev.drummodule.proto;

import android.app.Dialog;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

import dev.drummodule.testing.ShadowNativeEngine;
import dev.drummodule.testing.ShadowSongNative;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** A real touch held on a Play pad, sent through the window, opens the sound sheet. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "w400dp-h870dp-xxhdpi", shadows = {ShadowNativeEngine.class, ShadowSongNative.class},
        instrumentedPackages = "dev.drummodule.proto")
public class PadLongPressTest {
    @Test
    public void holdingAPadOpensTheSheet() throws Exception {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity a = c.get();
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS);
        File dir = new File(a.getExternalFilesDir("kits"), "K");
        dir.mkdirs();
        File kit = new File(dir, "k.sfz");
        try (FileOutputStream o = new FileOutputStream(kit)) {
            o.write("<region> key=36 sample=k.wav\n".getBytes());
        }
        boolean[] keys = new boolean[128];
        for (int n = 35; n < 60; n++) keys[n] = true;
        ShadowNativeEngine.keys = keys;
        Method load = MainActivity.class.getDeclaredMethod("loadKit", File.class);
        load.setAccessible(true);
        load.invoke(a, kit);
        for (int i = 0; i < 50; i++) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
        }
        Field sf = MainActivity.class.getDeclaredField("stage");
        sf.setAccessible(true);
        PadStageView stage = (PadStageView) sf.get(a);
        int[] loc = new int[2];
        stage.getLocationInWindow(loc);
        // Kick pad centre in design space: 145 + 48, 230 + 48.
        float scale = Math.min(stage.getWidth() / PadStageView.DESIGN_W, stage.getHeight() / PadStageView.DESIGN_H);
        float ox = (stage.getWidth() - PadStageView.DESIGN_W * scale) / 2f;
        float oy = (stage.getHeight() - PadStageView.DESIGN_H * scale) / 2f;
        float x = loc[0] + ox + 193 * scale, y = loc[1] + oy + 278 * scale;
        View root = a.getWindow().getDecorView();
        long t0 = SystemClock.uptimeMillis();
        root.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, x, y, 0));
        // A finger pressed on glass drifts: here past the normal touch slop
        // (which used to cancel the hold, or let the page's ScrollView take it).
        float slop = android.view.ViewConfiguration.get(a).getScaledTouchSlop();
        for (int i = 1; i <= 10; i++) {
            ShadowLooper.idleMainLooper(60, TimeUnit.MILLISECONDS);
            root.dispatchTouchEvent(MotionEvent.obtain(t0, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE,
                    x + slop * 0.6f * (i % 2), y + slop * 1.5f * (i % 3 == 0 ? 1 : 0), 0));
        }
        Dialog d = ShadowDialog.getLatestDialog();
        assertNotNull("no sheet after holding the kick pad", d);
        assertTrue(d.isShowing());
        root.dispatchTouchEvent(MotionEvent.obtain(t0, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0));
        d.dismiss();
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);

        // A quick hit plays and opens nothing.
        long t1 = SystemClock.uptimeMillis();
        root.dispatchTouchEvent(MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, x, y, 0));
        ShadowLooper.idleMainLooper(80, TimeUnit.MILLISECONDS);
        root.dispatchTouchEvent(MotionEvent.obtain(t1, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0));
        ShadowLooper.idleMainLooper(800, TimeUnit.MILLISECONDS);
        org.junit.Assert.assertSame(d, ShadowDialog.getLatestDialog());

        // Dragging to scroll the page cancels the hold.
        long t2 = SystemClock.uptimeMillis();
        root.dispatchTouchEvent(MotionEvent.obtain(t2, t2, MotionEvent.ACTION_DOWN, x, y, 0));
        for (int i = 1; i <= 10; i++) {
            ShadowLooper.idleMainLooper(60, TimeUnit.MILLISECONDS);
            root.dispatchTouchEvent(MotionEvent.obtain(t2, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE,
                    x, y - slop * i, 0));
        }
        root.dispatchTouchEvent(MotionEvent.obtain(t2, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y - slop * 10, 0));
        org.junit.Assert.assertSame(d, ShadowDialog.getLatestDialog());
        ShadowNativeEngine.keys = new boolean[128];
        c.pause().stop().destroy();
    }
}
