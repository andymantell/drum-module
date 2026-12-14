package dev.drummodule.proto;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Which app note a pad plays, given the kit's sampled notes and its note map. */
public class PadAvailabilityTest {
    // Notes the real Big Rusty basic e-kit has note-on regions for (host sfizz f9336e5).
    private static boolean[] bigRustyKeys() {
        boolean[] k = new boolean[128];
        for (int n : new int[] { 34, 36, 37, 38, 39, 40, 42, 43, 44, 45, 46, 47, 49, 50, 51, 52, 53, 54, 55, 56, 58 })
            k[n] = true;
        return k;
    }

    private static PadStageView.Pad pad(String id) {
        for (PadStageView.Pad p : PadStageView.PADS) if (p.id.equals(id)) return p;
        throw new AssertionError(id);
    }

    @Test
    public void storeNoteMapKeepsBigRustyTom1() {
        int[] map = new int[128];
        for (int i = 0; i < 128; i++) map[i] = i;
        map[48] = 47; // KitCatalog's Big Rusty map: tom 1 on its 14" tom
        map[50] = 47;
        map[47] = 45;
        // Tom 1's first counted note (48) maps to 47, which has samples.
        assertTrue(PadStageView.hasSample(pad("tom1"), bigRustyKeys(), map));
        assertEquals(48, PadStageView.playableNote(pad("tom1"), bigRustyKeys(), map));
    }

    @Test
    public void withoutMapTom1HasNoSample() {
        // No 48, and the 50 (Big Rusty's crash choke) doesn't count for tom 1.
        assertFalse(PadStageView.hasSample(pad("tom1"), bigRustyKeys(), null));
        assertTrue(PadStageView.hasSample(pad("snare"), bigRustyKeys(), null));
        assertFalse(PadStageView.hasSample(pad("crash2"), bigRustyKeys(), null));
    }
}
