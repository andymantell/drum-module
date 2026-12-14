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
    public void everyStoreKitHasSoundNames() {
        for (KitCatalog.Kit k : KitCatalog.KITS) {
            assertTrue(k.id, KitSoundNames.has(k.id));
            java.util.Map<Integer, String> m = KitSoundNames.forKit(k.id);
            assertTrue(k.id, m.size() >= 10);
            for (java.util.Map.Entry<Integer, String> e : m.entrySet()) {
                assertTrue(k.id + " " + e.getKey(), e.getKey() >= 0 && e.getKey() < 128);
                assertFalse(k.id + " " + e.getKey(), e.getValue().trim().isEmpty());
            }
        }
        assertEquals("16\" Sabian AA crash", KitSoundNames.forKit("avl-black-pearl").get(49));
        assertTrue(KitSoundNames.forKit("not-a-kit").isEmpty());
    }

    @Test
    public void storeNamesStillLookLikeTheirPad() {
        // The sound list puts a pad's likely sounds first by these words.
        assertTrue(SwapSheet.looksLike("crash", KitSoundNames.forKit("sm-drums").get(54)));
        assertTrue(SwapSheet.looksLike("ride", KitSoundNames.forKit("big-rusty").get(51)));
        assertTrue(SwapSheet.looksLike("tom1", KitSoundNames.forKit("naked").get(48)));
        assertTrue(SwapSheet.looksLike("hh", KitSoundNames.forKit("virtuosity").get(42)));
    }

    @Test
    public void cymbalLetteringOnlyShowsWhatTheNameStates() {
        assertEquals("17\u2033", PadStageView.cymbalSize("17\" Sabian AAX V-Crash"));
        assertEquals("CRASH", PadStageView.cymbalType("crash1", "17\" Sabian AAX V-Crash"));
        assertEquals("14\u2033", PadStageView.cymbalSize("14\" Sabian HHX Evolution hi-hat, closed"));
        assertEquals("HI-HAT", PadStageView.cymbalType("hh", "14\" Sabian HHX Evolution hi-hat, closed"));
        assertEquals("CHINA", PadStageView.cymbalType("crash2", "18\" Sabian HHX Evolution china"));
        // No size stated: type only. A stack names several sizes, so it shows none.
        assertNull(PadStageView.cymbalSize("Crash"));
        assertEquals("CRASH", PadStageView.cymbalType("crash1", "Crash"));
        assertNull(PadStageView.cymbalSize("Stack: 21\" Trowa ride, 16\" crash"));
        assertEquals("STACK", PadStageView.cymbalType("crash2", "Stack: 21\" Trowa ride, 16\" crash"));
        // Nothing stated: a blank cymbal.
        assertNull(PadStageView.cymbalSize(null));
        assertNull(PadStageView.cymbalType("crash1", "Cymbal 3"));
        assertNull(PadStageView.cymbalType("crash1", null));
    }

    @Test
    public void drumHeadLetteringAndLabels() {
        assertEquals("SNARE", PadStageView.drumType("14\" Ludwig snare"));
        assertEquals("14\u2033", PadStageView.cymbalSize("14\" Ludwig snare"));
        assertEquals("FLOOR TOM", PadStageView.drumType("16\" Pearl floor tom"));
        assertEquals("TOM", PadStageView.drumType("Tom 1 (highest)"));
        assertEquals("TOM", PadStageView.drumType("22\" snare played as a tom"));
        assertEquals("KICK", PadStageView.drumType("22\" Yamaha Recording Custom kick"));
        assertNull(PadStageView.drumType("Hand clap"));
        // Labels stay only where the name says more than the lettering.
        assertNull(PadStageView.labelBeyondLettering("16\" crash"));
        assertNull(PadStageView.labelBeyondLettering("Kick"));
        assertNull(PadStageView.labelBeyondLettering("Hi-hat"));
        assertEquals("Hybrid snare 3", PadStageView.labelBeyondLettering("Hybrid snare 3"));
        assertEquals("16\" Sabian AA crash", PadStageView.labelBeyondLettering("16\" Sabian AA crash"));
        assertEquals("Hi-hat tight", PadStageView.labelBeyondLettering("Hi-hat tight"));
    }
}
