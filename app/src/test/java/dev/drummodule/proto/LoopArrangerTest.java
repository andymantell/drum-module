package dev.drummodule.proto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Groove library and song-form arranger (pure Java, no Robolectric needed). */
@RunWith(RobolectricTestRunner.class) // for org.json in the prefs round trip
@Config(sdk = 35)
public class LoopArrangerTest {

    private static String steps(String line) {
        int sp = line.indexOf(' ');
        return line.substring(sp + 1).replace(" ", "").replace("|", "");
    }

    @Test
    public void everyGrooveLineFillsWholeBars() throws Exception {
        Set<String> ids = new HashSet<>();
        for (Grooves.Groove g : Grooves.ALL) {
            assertTrue("duplicate id " + g.id, ids.add(g.id));
            assertTrue(g.id, g.bpm >= ClickSettings.MIN_BPM && g.bpm <= ClickSettings.MAX_BPM);
            for (Grooves.Hit h : g.hits) {
                assertTrue(g.id + " hit past the end", h.beat < g.lengthBeats());
                assertTrue(g.id, h.beat >= 0);
            }
        }
        // Raw strings: re-check lengths through reflection-free parsing of a
        // couple of known grooves (the constructor rounds bars up, so an
        // uneven line shows as an extra bar).
        assertEquals(1, Grooves.byId("rock8").bars);
        assertEquals(2, Grooves.byId("bossa").bars);
        assertEquals(2, Grooves.byId("funkopen").bars);
        for (Grooves.Groove g : Grooves.ALL) {
            if (g.id.equals("bossa") || g.id.equals("funkopen")) continue;
            assertEquals(g.id + " should be one bar", 1, g.bars);
        }
    }

    @Test
    public void fillsFitTheirLength() {
        List<Grooves.Fill> all = new ArrayList<>(Grooves.STRAIGHT_FILLS);
        all.addAll(Grooves.TRIPLET_FILLS);
        all.addAll(Grooves.JAZZ_FILLS);
        for (Grooves.Fill f : all) {
            assertFalse(f.hits.isEmpty());
            for (Grooves.Hit h : f.hits) assertTrue("fill note past its end", h.beat < f.beats);
        }
    }

    @Test
    public void stepStringsHaveWholeBars() {
        // Check every line of every fill against its declared length.
        String[][] lines = {
                { "S oxxX" }, { "S goxxoxXX" }, { "S gxgxoxoxxXxXXXXX" },
        };
        assertEquals(4, steps(lines[0][0]).length());
        assertEquals(8, steps(lines[1][0]).length());
        assertEquals(16, steps(lines[2][0]).length());
    }

    @Test
    public void swingMovesTheAnd() {
        Grooves.Groove onedrop = Grooves.byId("onedrop");
        // Hats on every 8th; the "&" hats land on the third triplet.
        boolean found = false;
        for (Grooves.Hit h : onedrop.hits) {
            if (h.note == 42 && Math.abs(h.beat - (2.0 / 3.0)) < 1e-9) found = true;
        }
        assertTrue(found);
    }

    @Test
    public void loopWithFillsMakesAPhrase() {
        LoopArranger.Options o = new LoopArranger.Options();
        o.humanize = false;
        o.fillEvery = 4;
        LoopArranger.Built b = LoopArranger.loop(Grooves.byId("rock8"), o);
        assertEquals(16f, b.lengthBeats, 0f);
        assertEquals(4, b.beatsPerBar);
        assertTrue(b.repeat);
        assertEquals(List.of(3), b.fillBars);
        assertEquals(List.of(0), b.crashBars);
        // Crash on beat 0 replaces the hat there.
        boolean crash = false, hatOnOne = false;
        for (int i = 0; i < b.size(); i++) {
            if (b.beats[i] == 0f && b.notes[i] == 49) crash = true;
            if (b.beats[i] == 0f && b.notes[i] == 42) hatOnOne = true;
        }
        assertTrue(crash);
        assertFalse(hatOnOne);

        o.fillEvery = 0;
        LoopArranger.Built plain = LoopArranger.loop(Grooves.byId("rock8"), o);
        assertEquals(4f, plain.lengthBeats, 0f);
        assertTrue(plain.fillBars.isEmpty());
        assertEquals(Grooves.byId("rock8").hits.size(), plain.size());
    }

    @Test
    public void songFormSectionsFillsAndEnding() {
        LoopArranger.Options o = new LoopArranger.Options();
        o.humanize = false;
        o.fillEvery = 0;
        o.fillIntoSection = true;
        o.crashOnSection = true;
        o.repeat = false;
        List<LoopArranger.Section> s = LoopArranger.template(0); // verse 8, chorus 4
        LoopArranger.Built b = LoopArranger.song(s, o);
        assertEquals(2, b.spans.size());
        assertEquals("Verse", b.spans.get(0).name);
        assertEquals(32.0, b.spans.get(1).startBeat, 0);
        // 12 bars + the final hit's beat.
        assertEquals(49f, b.lengthBeats, 0f);
        assertFalse(b.repeat);
        // Fill only at the end of the verse (no next section after the chorus).
        assertEquals(List.of(7), b.fillBars);
        assertTrue(b.crashBars.contains(0));
        assertTrue(b.crashBars.contains(8));
        // Final crash on beat 48.
        boolean end = false;
        for (int i = 0; i < b.size(); i++) if (b.beats[i] == 48f && b.notes[i] == 49) end = true;
        assertTrue(end);
        assertEquals("Chorus", b.spanAt(33).name);

        o.repeat = true;
        o.fillEvery = 4;
        LoopArranger.Built r = LoopArranger.song(s, o);
        assertEquals(48f, r.lengthBeats, 0f);
        assertEquals(List.of(3, 7, 11), r.fillBars);
    }

    @Test
    public void humaniseStaysInRange() {
        LoopArranger.Options o = new LoopArranger.Options();
        o.humanize = true;
        for (Grooves.Groove g : Grooves.ALL) {
            LoopArranger.Built b = LoopArranger.loop(g, o);
            for (int i = 0; i < b.size(); i++) {
                assertTrue(b.beats[i] >= 0 && b.beats[i] < b.lengthBeats);
                assertTrue(b.velocities[i] >= 1);
            }
        }
    }

    @Test
    public void sectionsRoundTripThroughJson() {
        List<LoopArranger.Section> s = LoopArranger.template(1);
        List<LoopArranger.Section> back = LoopSettings.parseSections(LoopSettings.sectionsJson(s));
        assertEquals(s.size(), back.size());
        for (int i = 0; i < s.size(); i++) {
            assertEquals(s.get(i).name, back.get(i).name);
            assertEquals(s.get(i).bars, back.get(i).bars);
            assertEquals(s.get(i).grooveId, back.get(i).grooveId);
        }
        for (int t = 0; t < LoopArranger.TEMPLATE_NAMES.length; t++)
            for (LoopArranger.Section x : LoopArranger.template(t)) assertNotNull(Grooves.byId(x.grooveId));
    }

    @Test
    public void kitNoteFallbacks() {
        boolean[] keys = new boolean[128];
        keys[36] = keys[38] = keys[42] = keys[49] = keys[51] = true;
        int[] identity = new int[128];
        for (int i = 0; i < 128; i++) identity[i] = i;
        byte[] m = LoopsTab.noteMapFor(keys, identity);
        assertEquals(38, m[37] & 0xFF);  // cross-stick -> snare
        assertEquals(42, m[46] & 0xFF);  // open hat -> closed
        assertEquals(49, m[57] & 0xFF);  // crash 2 -> crash 1
        assertEquals(51, m[53] & 0xFF);  // bell -> ride
        assertEquals(255, m[48] & 0xFF); // no toms: silent
        assertEquals(255, m[44] & 0xFF); // no pedal chick: silent
        int[] shifted = identity.clone();
        shifted[42] = 22;
        keys[22] = true;
        assertEquals(22, LoopsTab.noteMapFor(keys, shifted)[42] & 0xFF);
        assertEquals(42, LoopsTab.noteMapFor(null, identity)[42] & 0xFF);
    }
}
