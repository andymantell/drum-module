package dev.drummodule.proto;

import org.junit.Test;

import java.util.TreeMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Long-press pad swaps: choosing, trading, saving and naming kit sounds. */
public class KitSwapsTest {
    private static int[] smDrumsMap() {
        int[] map = new int[128];
        for (int i = 0; i < 128; i++) map[i] = i;
        // KitCatalog's SM Drums map (docs/kit-store.md): crash 1 on 56, crash 2 on 57.
        map[49] = 56;
        map[51] = 62;
        map[53] = 63;
        return map;
    }

    @Test
    public void choosingAFreeSoundOnlyMovesThatPad() {
        int[] defaults = smDrumsMap();
        TreeMap<Integer, Integer> swaps = new TreeMap<>();
        assertNull(KitSwaps.choose(swaps, defaults, 49, 54)); // crash 1 -> Crash 13
        int[] now = KitSwaps.apply(defaults, swaps);
        assertEquals(54, now[49]);
        assertEquals(57, now[57]);
        assertEquals("49=54", KitSwaps.format(swaps));
    }

    @Test
    public void choosingAnotherPadsSoundTradesThem() {
        int[] defaults = smDrumsMap();
        TreeMap<Integer, Integer> swaps = new TreeMap<>();
        KitSwaps.Slot traded = KitSwaps.choose(swaps, defaults, 49, 57); // crash 1 takes crash 2's cymbal
        assertEquals(57, traded.appNote);
        int[] now = KitSwaps.apply(defaults, swaps);
        assertEquals(57, now[49]);
        assertEquals(56, now[57]);
        // Trading back again leaves no swaps at all.
        KitSwaps.choose(swaps, defaults, 49, 56);
        assertTrue(swaps.isEmpty());
    }

    @Test
    public void resetOnlyTouchesThatPad() {
        int[] defaults = smDrumsMap();
        TreeMap<Integer, Integer> swaps = new TreeMap<>();
        KitSwaps.choose(swaps, defaults, 38, 52); // snare head
        KitSwaps.choose(swaps, defaults, 40, 65); // snare rim
        KitSwaps.choose(swaps, defaults, 48, 47); // tom 1 takes 47 (nothing else on it)
        assertTrue(KitSwaps.padSwapped(swaps, "snare"));
        KitSwaps.reset(swaps, "snare");
        assertFalse(KitSwaps.padSwapped(swaps, "snare"));
        assertTrue(KitSwaps.padSwapped(swaps, "tom1"));
    }

    @Test
    public void parseSkipsJunk() {
        TreeMap<Integer, Integer> m = KitSwaps.parse("49=54,x=1,57=200,51=60,99=3");
        assertEquals("49=54,51=60", KitSwaps.format(m));
    }

    @Test
    public void soundNamesFromSampleFiles() {
        assertEquals("Crash 13in R edge", KitSwaps.soundName(
                "..\\Samples\\SMD Cymbals Stereo (Samples)\\Crash (Samples)\\Crash 13 (Samples)\\RR1\\01_Crash_13in_R_edge_RR1.wav"));
        assertEquals("Ride Bell 17in L Tip", KitSwaps.soundName(
                "..\\Samples\\Ride 17 Bell (Samples)\\RR1\\01_Ride_Bell_17in_L_Tip_RR1.wav"));
        assertEquals("Snare65 Reg", KitSwaps.soundName("Snare65_Reg_Stereo\\RR1\\01_Snare65_Reg_Stereo_RR1.wav"));
        // A file name that is only numbers: the folder names it.
        assertEquals("Floor Tom", KitSwaps.soundName("samples/Floor Tom/03.flac"));
        assertEquals("kick", KitSwaps.soundName("kick_v5_rr2.wav"));
        assertEquals("", KitSwaps.soundName(null));
    }

    @Test
    public void likelySoundsForAPad() {
        assertTrue(SwapSheet.looksLike("crash2", "China 18"));
        assertTrue(SwapSheet.looksLike("snare", "Sidestick"));
        assertTrue(SwapSheet.looksLike("snare", "RimShot Str HyB1"));
        assertTrue(SwapSheet.looksLike("floor", "Tom 16 floor"));
        assertFalse(SwapSheet.looksLike("crash", "Ride Bell 17in"));
        assertFalse(SwapSheet.looksLike("kick", "Snare65 Reg"));
    }

    @Test
    public void smDrumsHasALooseHatForHalfOpenAndOtherKitsDoNot() {
        assertEquals(44, KitCatalog.byId("sm-drums").halfOpenHat);
        // The app's pedal note 44 still plays SM Drums' foot chick, not the loose hat.
        assertEquals(50, KitCatalog.byId("sm-drums").noteMap()[44]);
        for (KitCatalog.Kit k : KitCatalog.KITS)
            if (!k.id.equals("sm-drums")) assertEquals(k.id, -1, k.halfOpenHat);
    }

    @Test
    public void smDrumsCrossfadedHatKeyIsFreeAndOnlySmHasOne() {
        KitCatalog.Kit sm = KitCatalog.byId("sm-drums");
        assertEquals(66, sm.xfadeHat);
        assertTrue(sm.edits[0][2].contains("#define $HHOPENKEY 66"));
        assertTrue(sm.edits[0][2].startsWith(sm.edits[0][1]));
        for (int[] p : sm.notes) assertFalse(p[1] == 66); // no pad note lands on it by default
        for (KitCatalog.Kit k : KitCatalog.KITS)
            if (!k.id.equals("sm-drums")) assertEquals(k.id, -1, k.xfadeHat);
    }

    @Test
    public void everyStoreKitShowsItsHiHatOpenings() {
        for (KitCatalog.Kit k : KitCatalog.KITS) {
            assertTrue(k.id, k.hatOpenings >= 2);
            assertTrue(k.id, k.hatLabel().startsWith("Hi-hat: " + k.hatOpenings + " openings ("));
        }
        assertEquals(6, KitCatalog.byId("big-rusty").hatOpenings);
    }
}
