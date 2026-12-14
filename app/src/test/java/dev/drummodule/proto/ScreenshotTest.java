package dev.drummodule.proto;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;

import dev.drummodule.testing.ShadowNativeEngine;
import dev.drummodule.testing.ShadowSongNative;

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
@Config(sdk = 35, qualifiers = "w400dp-h870dp-xxhdpi", shadows = {ShadowNativeEngine.class, ShadowSongNative.class},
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

        // Recording: two saved takes, then a take in progress, then the Takes sheet.
        fakeTake(a, "Take 14 Dec 18:02", "Virtuosity Drums", 154, true, true);
        fakeTake(a, "Groove practice", "SM Drums", 83, false, false);
        Field tf = MainActivity.class.getDeclaredField("takesPanel");
        tf.setAccessible(true);
        TakesPanel tp = (TakesPanel) tf.get(a);
        ShadowNativeEngine.recording = true;
        ShadowNativeEngine.recFrames = 48000L * 83;
        Field rf = TakesPanel.class.getDeclaredField("recording");
        rf.setAccessible(true);
        rf.set(tp, Takes.load(Takes.list(a).get(0).dir));
        ShadowLooper.idleMainLooper(250, TimeUnit.MILLISECONDS);
        shot(a, "18-play-recording");
        rf.set(tp, null);
        ShadowNativeEngine.recording = false;
        tp.openSheet();
        ShadowNativeEngine.player[3] = 48000L * 37;
        ShadowLooper.idleMainLooper(250, TimeUnit.MILLISECONDS);
        shotView(tp.sheetDialog().getWindow().getDecorView(), "19-takes-sheet");
        tp.sheetDialog().dismiss();
        pa.sheetDialog().dismiss();
        // Same sheet with the song-file source chosen and a song loaded.
        Field sf = MainActivity.class.getDeclaredField("songPlayer");
        sf.setAccessible(true);
        SongPlayer sp = (SongPlayer) sf.get(a);
        java.lang.reflect.Method pick = PlayAlongPanel.class.getDeclaredMethod("pick", String.class);
        pick.setAccessible(true);
        pa.openSheet();
        pick.invoke(pa, "file");
        sp.showLoadedForTest("Practice track - Late Night Groove.mp3", 214, 70);
        ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
        shotView(pa.sheetDialog().getWindow().getDecorView(), "2c-play-along-file");
        pa.sheetDialog().dismiss();
        shot(a, "2d-play-file-quick-card");
        pick.invoke(pa, "apps");

        call(a, "showTab", 1);
        shot(a, "3-kits");
        call(a, "showKitsPage", 1);
        shot(a, "3b-kits-store");
        call(a, "showKitsPage", 0);
        call(a, "showTab", 2);
        shot(a, "4-fx");
        call(a, "showTab", 4);
        shot(a, "5-click");
        call(a, "showTab", 5);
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
        View setup = ((View[]) pages.get(a))[5];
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

    /** Mix tab: mixer, effects and outputs (with a kick on its own output and the click on 3-4). */
    @Test
    public void renderMix() throws Exception {
        outDir.mkdirs();
        android.content.Context ctx = androidx_test_context();
        ctx.getSharedPreferences("drum", 0).edit()
                .putString("mix:default", "{\"volume\":[0,2,-1.5,0,0,0,-3,0,0,0,0],\"pan\":[0,0,0,-30,-10,25,-40,-40,-50,50,40],"
                        + "\"tune\":[0,-1,0.5,0,0,0,0,0,0,0,0],\"mute\":[false,false,false,false,false,false,false,false,false,true,false]}")
                .putString("routing", "{\"main\":0,\"pads\":[{},{\"dest\":258,\"alsoMain\":false}],"
                        + "\"sources\":[{\"dest\":2,\"alsoMain\":false},{\"dest\":-1}]}")
                .putInt("usbOutputsSeen", 10)
                .commit();
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity a = c.get();
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS);
        call(a, "showTab", 2);
        ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS);
        shot(a, "18-mix-mixer");
        Field pages = MainActivity.class.getDeclaredField("tabPages");
        pages.setAccessible(true);
        View mixFrame = ((View[]) pages.get(a))[2];
        View scroll = ((android.view.ViewGroup) mixFrame).getChildAt(1);
        scroll.scrollTo(0, 100000);
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        shot(a, "19-mix-mixer-end");
        scroll.scrollTo(0, 0);
        Field mt = MainActivity.class.getDeclaredField("mixTab");
        mt.setAccessible(true);
        MixTab mix = (MixTab) mt.get(a);
        Method ec = MixTab.class.getDeclaredMethod("editComp", int.class,
                Class.forName("dev.drummodule.proto.MixTab$ChannelStrip"));
        ec.setAccessible(true);
        Field sf = MixTab.class.getDeclaredField("strips");
        sf.setAccessible(true);
        ec.invoke(mix, 2, ((Object[]) sf.get(mix))[2]);
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        android.app.Dialog cd = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        shotView(cd.getWindow().getDecorView(), "18b-mix-pad-compressor");
        cd.dismiss();
        mix.showPage(MixTab.PAGE_FX);
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        shot(a, "20-mix-effects");
        scroll.scrollTo(0, Skin.dp(420));
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        shot(a, "20b-mix-effects-compressor");
        scroll.scrollTo(0, 0);
        mix.showPage(MixTab.PAGE_OUTPUTS);
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        shot(a, "21-mix-outputs");
        scroll.scrollTo(0, 100000);
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        shot(a, "22-mix-outputs-end");
        c.pause().stop().destroy();
    }

    /** Mix > Effects with the reverb on a real space (impulse response) and the spaces store. */
    @Test
    public void renderSpaces() throws Exception {
        outDir.mkdirs();
        android.content.Context ctx = androidx_test_context();
        // Pretend the Chatham pack is installed: manifest plus the chosen .wav.
        java.io.File irs = ctx.getExternalFilesDir("irs");
        KitCatalog.Kit pack = IrCatalog.SONIC_PALIMPSEST;
        java.io.File dir = KitInstaller.installDir(irs, pack);
        java.io.File wav = new java.io.File(dir, pack.entries.get(0).path);
        wav.getParentFile().mkdirs();
        new java.io.FileOutputStream(wav).close();
        KitInstaller.writeManifest(pack, dir);
        ctx.getSharedPreferences("drum", 0).edit()
                .putString("fx:default", "{\"revOn\":true,\"revIr\":true,\"irId\":\"" + pack.id + "/"
                        + pack.entries.get(0).path + "\",\"mix\":22}")
                .commit();
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity a = c.get();
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS);
        call(a, "showTab", 2);
        Field mt = MainActivity.class.getDeclaredField("mixTab");
        mt.setAccessible(true);
        MixTab mix = (MixTab) mt.get(a);
        mix.showPage(MixTab.PAGE_FX);
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS);
        Field pages = MainActivity.class.getDeclaredField("tabPages");
        pages.setAccessible(true);
        View scroll = ((android.view.ViewGroup) ((View[]) pages.get(a))[2]).getChildAt(1);
        scroll.scrollTo(0, Skin.dp(330));
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        shot(a, "20b-mix-effects-real-space");
        scroll.scrollTo(0, 100000);
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        shot(a, "20c-mix-effects-spaces-store");
        c.pause().stop().destroy();
    }

    private static android.content.Context androidx_test_context() {
        return org.robolectric.RuntimeEnvironment.getApplication();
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

    @Test
    public void renderLoops() throws Exception {
        outDir.mkdirs();
        ShadowNativeEngine.loopRunning = false;
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity a = c.get();
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS);
        call(a, "showTab", 3);
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS);
        shot(a, "23-loops-stopped");
        // Playing (the stub reports beat 5.5: bar 2 of the 4-bar phrase, beat 2).
        ShadowNativeEngine.loopRunning = true;
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS);
        shot(a, "24-loops-playing");
        Field pages = MainActivity.class.getDeclaredField("tabPages");
        pages.setAccessible(true);
        View loops = ((View[]) pages.get(a))[3];
        loops.scrollTo(0, 100000);
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        shot(a, "25-loops-fills");
        loops.scrollTo(0, 0);
        // Song form.
        Field lf = MainActivity.class.getDeclaredField("loopsTab");
        lf.setAccessible(true);
        LoopsTab lt = (LoopsTab) lf.get(a);
        Field sf = LoopsTab.class.getDeclaredField("settings");
        sf.setAccessible(true);
        LoopSettings ls = (LoopSettings) sf.get(lt);
        ls.mode = LoopSettings.MODE_SONG;
        java.lang.reflect.Method showMode = LoopsTab.class.getDeclaredMethod("showMode");
        showMode.setAccessible(true);
        showMode.invoke(lt);
        java.lang.reflect.Method push = LoopsTab.class.getDeclaredMethod("push", int.class);
        push.setAccessible(true);
        push.invoke(lt, 0);
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS);
        shot(a, "26-loops-song");
        loops.scrollTo(0, a.getResources().getDisplayMetrics().heightPixels * 2 / 3);
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        shot(a, "27-loops-song-sections");
        call(a, "showTab", 0);
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS);
        View play = ((View[]) pages.get(a))[0];
        play.scrollTo(0, 100000);
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        shot(a, "28-play-loop-card");
        ShadowNativeEngine.loopRunning = false;
    }

    /** Long-press a pad: the sound picker, on SM Drums (its real keys and sample paths). */
    @Test
    public void renderPadSwap() throws Exception {
        outDir.mkdirs();
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity a = c.get();
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS);
        File root = new File(a.getExternalFilesDir("kits"), "SM Drums");
        File dir = new File(root, "Programs");
        dir.mkdirs();
        try (FileOutputStream o = new FileOutputStream(new File(root, KitInstaller.MANIFEST))) {
            o.write("id=sm-drums\n".getBytes());
        }
        File kit = new File(dir, "SM_Drums_kit.sfz");
        try (FileOutputStream o = new FileOutputStream(kit)) {
            o.write("<region> key=36 sample=k.wav\n".getBytes());
        }
        String cym = "..\\Samples\\SMD Cymbals Stereo (Samples)\\";
        String drm = "..\\Samples\\SMDrum Stereo (Samples)\\";
        Object[][] sm = {
                { 36, drm + "Kik_Stereo\\RR1\\01_Kik_Stereo_RR1.wav" },
                { 37, drm + "SideStick_Stereo\\RR1\\01_SideStick_Stereo_RR1.wav" },
                { 38, drm + "SMD_Snr_Str_HyB3 (Samples)\\RR1\\01_Snr_HyB3_RR1.wav" },
                { 39, drm + "SMD RimShot_Str_HyB1 (Samples)\\RR1\\01_RimShot_Str_HyB1_RR1.wav" },
                { 40, drm + "SMD_Snr_Str_HyB2 (Samples)\\RR1\\01_Snr_HyB2_RR1.wav" },
                { 41, drm + "SMD_Snr_Str_HyB1 (Samples)\\RR1\\01_Snr65NR_Ster_HB_RR1.wav" },
                { 42, cym + "Hi-Hat (Samples)\\01 Hat Tight 1\\RR1\\01_Hat_Tight_Cnt_RR1.wav" },
                { 43, drm + "Toms_Stereo\\Tom4\\RR1\\01_Tom4_Stereo_RR1.wav" },
                { 44, cym + "Hi-Hat (Samples)\\02 Hat, Loose\\RR1\\01_Hat_Loose_Cnt_RR1.wav" },
                { 45, drm + "Toms_Stereo\\Tom3\\RR1\\01_Tom3_Stereo_RR1.wav" },
                { 46, cym + "Hi-Hat (Samples)\\03 Hat, Open\\RR1\\01_Hat_Open_RR1.wav" },
                { 47, drm + "Toms_Stereo\\Tom2\\RR1\\01_Tom2_Stereo_RR1.wav" },
                { 48, drm + "Toms_Stereo\\Tom1\\RR1\\01_Tom1_Stereo_RR1.wav" },
                { 49, cym + "Hi-Hat (Samples)\\04 Hat, Foot, Open\\RR1\\01_Hat_Foot_Open_RR1.wav" },
                { 50, cym + "Hi-Hat (Samples)\\05 Hat, Foot\\RR1\\01_Hat_Foot_RR1.wav" },
                { 51, cym + "Hi-Hat (Samples)\\06 Hat,Closed-Open\\RR1\\01_Hat_Clsd_Opn_RR1.wav" },
                { 52, drm + "Snare65_NR_Stereo\\RR1\\01_Snare65_NR_Stereo_RR1.wav" },
                { 53, drm + "Snare67_NR_Stereo\\RR1\\01_Snare67_NR_Stereo_RR1.wav" },
                { 54, cym + "Crash (Samples)\\Crash 13 (Samples)\\RR1\\01_Crash_13in_R_edge_RR1.wav" },
                { 55, cym + "Crash (Samples)\\Crash 15 (Samples)\\RR1\\01_Crash_15in_L_edge_RR1.wav" },
                { 56, cym + "Crash (Samples)\\Crash 16 (Samples)\\RR1\\01_Crash_16in_R_edge_RR1.wav" },
                { 57, cym + "Crash (Samples)\\Crash 17 (Samples)\\RR1\\01_Crash_17in_L_edge_RR1.wav" },
                { 58, cym + "Crash (Samples)\\China Cymbal (Samples)\\RR1\\01_China_RR1.wav" },
                { 60, cym + "Ride (Samples)\\Ride 17 (Samples)\\RR1\\01_Ride_17in_L_Cnt_Tip_RR1.wav" },
                { 61, cym + "Ride (Samples)\\Ride 17 Bell (Samples)\\RR1\\01_Ride_Bell_17in_L_Tip_RR1.wav" },
                { 62, cym + "Ride (Samples)\\Ride 20 (Samples)\\RR1\\01_Ride_20in_R_Cnt_Tip_RR1.wav" },
                { 63, cym + "Ride (Samples)\\Ride 20 Bell (Samples)\\RR1\\01_Ride_Bell_20in_R_Tip_RR1.wav" },
                { 64, drm + "Snare65_Reg_Stereo\\RR1\\01_Snare65_Reg_Stereo_RR1.wav" },
                { 65, drm + "RimShot_Stereo\\RR1\\01_RimShot_Stereo_RR1.wav" },
        };
        boolean[] keys = new boolean[128];
        String[] samples = new String[128];
        for (Object[] e : sm) {
            keys[(Integer) e[0]] = true;
            samples[(Integer) e[0]] = (String) e[1];
        }
        ShadowNativeEngine.keys = keys;
        ShadowNativeEngine.samples = samples;
        invoke(a, "refreshKits");
        invoke(a, "loadKit", kit);
        for (int i = 0; i < 50; i++) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
        }
        Field sf = MainActivity.class.getDeclaredField("stage");
        sf.setAccessible(true);
        PadStageView stage = (PadStageView) sf.get(a);
        PadStageView.Pad crash = null;
        for (PadStageView.Pad p : PadStageView.PADS) if (p.id.equals("crash")) crash = p;
        invoke(a, "showSwapSheet", crash);
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        android.app.Dialog d = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        shotView(d.getWindow().getDecorView(), "29-swap-crash-sheet");
        // Pick Crash 17 (crash 2's cymbal): the two crashes trade.
        Field hf = MainActivity.class.getDeclaredField("kitSwaps");
        hf.setAccessible(true);
        Field df = MainActivity.class.getDeclaredField("kitDefaultNoteMap");
        df.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.TreeMap<Integer, Integer> swaps = (java.util.TreeMap<Integer, Integer>) hf.get(a);
        KitSwaps.choose(swaps, (int[]) df.get(a), 49, 57);
        invoke(a, "applyKitSwaps");
        d.dismiss();
        invoke(a, "showSwapSheet", crash);
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        d = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        shotView(d.getWindow().getDecorView(), "30-swap-crash-traded");
        d.dismiss();
        PadStageView.Pad snare = null;
        for (PadStageView.Pad p : PadStageView.PADS) if (p.id.equals("snare")) snare = p;
        invoke(a, "showSwapSheet", snare);
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        d = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        shotView(d.getWindow().getDecorView(), "31-swap-snare-sheet");
        d.dismiss();
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        shot(a, "32-play-swapped");
        ShadowNativeEngine.keys = new boolean[128];
        ShadowNativeEngine.samples = new String[128];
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

    /** A take folder with WAV headers sized for `seconds` (no audio data needed for the list). */
    private static void fakeTake(MainActivity a, String name, String kit, int seconds, boolean click, boolean track)
            throws Exception {
        Takes.Take t = Takes.create(a, "/kits/x.sfz", kit, 120);
        t.name = name;
        t.sampleRate = 48000;
        t.frames = 48000L * seconds;
        t.save();
        for (int i = 0; i < 3; i++) {
            if ((i == 1 && !click) || (i == 2 && !track)) continue;
            try (FileOutputStream out = new FileOutputStream(t.stem(i))) {
                out.write(new byte[44]);
            }
        }
        try (FileOutputStream out = new FileOutputStream(new java.io.File(t.dir, Takes.EVENTS))) {
            out.write(new byte[12]);
        }
        Thread.sleep(5);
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
