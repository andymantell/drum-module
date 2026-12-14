package dev.drummodule.proto;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import dev.drummodule.testing.ShadowNativeEngine;
import dev.drummodule.testing.ShadowSongNative;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Long-press to remove kits in Kits > Installed, for imported and store kits. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "w400dp-h870dp-xxhdpi", shadows = {ShadowNativeEngine.class, ShadowSongNative.class},
        instrumentedPackages = "dev.drummodule.proto")
public class KitRemoveTest {

    private static void write(File f) throws Exception {
        f.getParentFile().mkdirs();
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write("<region> sample=a.wav".getBytes());
        }
    }

    private MainActivity setUp(File[] kitsOut) throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        File root = a.getExternalFilesDir("kits");
        kitsOut[0] = root;
        // One import that picked a parent folder holding two kits, plus a single-kit import.
        write(new File(root, "My kits/Black Pearl/Black Pearl.sfz"));
        write(new File(root, "My kits/Black Pearl/a.wav"));
        write(new File(root, "My kits/Red Zep/Red Zep.sfz"));
        write(new File(root, "Solo/Solo.sfz"));
        call(a, "refreshKits");
        return a;
    }

    @Test
    public void removesOnlyTheChosenKitFromAMultiKitImport() throws Exception {
        File[] root = new File[1];
        MainActivity a = setUp(root);
        longPress(a, "Red Zep");
        AlertDialog d = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull("no dialog", d);
        d.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        drain(a);
        assertFalse(new File(root[0], "My kits/Red Zep").exists());
        assertTrue(new File(root[0], "My kits/Black Pearl/Black Pearl.sfz").exists());
    }

    @Test
    public void canRemoveTheLoadedKitAndItUnloads() throws Exception {
        File[] root = new File[1];
        MainActivity a = setUp(root);
        File solo = new File(root[0], "Solo/Solo.sfz");
        setField(a, "loadedKitPath", solo.getAbsolutePath());
        longPress(a, "Solo");
        AlertDialog d = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull("no dialog for the loaded kit", d);
        d.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        drain(a);
        assertFalse(new File(root[0], "Solo").exists());
        assertEquals(null, getField(a, "loadedKitPath"));
    }

    @Test
    public void otherKitInSameImportCanBeRemovedWhileOneIsLoaded() throws Exception {
        File[] root = new File[1];
        MainActivity a = setUp(root);
        setField(a, "loadedKitPath", new File(root[0], "My kits/Black Pearl/Black Pearl.sfz").getAbsolutePath());
        longPress(a, "Red Zep");
        AlertDialog d = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull("no dialog", d);
        d.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        drain(a);
        assertFalse(new File(root[0], "My kits/Red Zep").exists());
        assertTrue(new File(root[0], "My kits/Black Pearl/Black Pearl.sfz").exists());
    }

    private File storeKit(File root) throws Exception {
        // A store download with two kits sharing samples (Unruly: sticks and brushes).
        File dir = new File(root, "store-unruly");
        write(new File(dir, "Programs/01-kit-sticks-ekit.sfz"));
        write(new File(dir, "Programs/02-kit-brushes-ekit.sfz"));
        write(new File(dir, "Samples/kick_1.wav"));
        KitInstaller.writeManifest(KitCatalog.byId("unruly"), dir);
        return dir;
    }

    @Test
    public void storeDownloadRemoveThisOneKeepsTheOthersAndSamples() throws Exception {
        File[] root = new File[1];
        MainActivity a = setUp(root);
        File dir = storeKit(root[0]);
        call(a, "refreshKits");
        longPress(a, "Unruly Drums (brushes)");
        AlertDialog d = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(d);
        assertEquals("Remove all 2", d.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());
        d.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
        drain(a);
        assertTrue(new File(dir, "Samples/kick_1.wav").exists());
        assertTrue(new File(dir, "Programs/02-kit-brushes-ekit.sfz").exists());
        assertEquals(1, KitInstaller.listedCount(root[0], KitCatalog.byId("unruly")));
        assertFalse(contains((View) getField(a, "kitList"), "Unruly Drums (brushes)"));
        assertTrue(contains((View) getField(a, "kitList"), "Unruly Drums"));
    }

    @Test
    public void storeDownloadRemoveAllDeletesIt() throws Exception {
        File[] root = new File[1];
        MainActivity a = setUp(root);
        File dir = storeKit(root[0]);
        call(a, "refreshKits");
        longPress(a, "Unruly Drums");
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        drain(a);
        assertFalse(dir.exists());
    }

    @Test
    public void importedFolderWithTwoKitsRemoveThisOneDeletesOnlyItsSfz() throws Exception {
        File[] root = new File[1];
        MainActivity a = setUp(root);
        write(new File(root[0], "Pair/One.sfz"));
        write(new File(root[0], "Pair/Two.sfz"));
        write(new File(root[0], "Pair/s.wav"));
        call(a, "refreshKits");
        longPress(a, "One");
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
        drain(a);
        assertFalse(new File(root[0], "Pair/One.sfz").exists());
        assertTrue(new File(root[0], "Pair/Two.sfz").exists());
        assertTrue(new File(root[0], "Pair/s.wav").exists());
    }

    // ------------------------------------------------------------------ helpers

    private static void longPress(MainActivity a, String name) throws Exception {
        ViewGroup list = (ViewGroup) getField(a, "kitList");
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            if (contains(row, name)) {
                assertTrue(row.performLongClick());
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
                return;
            }
        }
        throw new AssertionError("no row for " + name);
    }

    private static boolean contains(View v, String text) {
        if (v instanceof TextView && text.contentEquals(((TextView) v).getText())) return true;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) if (contains(g.getChildAt(i), text)) return true;
        }
        return false;
    }

    private static void drain(MainActivity a) throws Exception {
        java.util.concurrent.ExecutorService w = (java.util.concurrent.ExecutorService) getField(a, "worker");
        w.submit(() -> {}).get(10, TimeUnit.SECONDS);
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
    }

    private static void call(Object o, String m) throws Exception {
        Method x = o.getClass().getDeclaredMethod(m);
        x.setAccessible(true);
        x.invoke(o);
    }

    private static Object getField(Object o, String f) throws Exception {
        Field x = o.getClass().getDeclaredField(f);
        x.setAccessible(true);
        return x.get(o);
    }

    private static void setField(Object o, String f, Object v) throws Exception {
        Field x = o.getClass().getDeclaredField(f);
        x.setAccessible(true);
        x.set(o, v);
    }
}
