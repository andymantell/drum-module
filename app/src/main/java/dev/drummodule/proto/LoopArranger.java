package dev.drummodule.proto;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Turns a groove (Loop mode) or a song form (Song mode: sections with bar
 * counts and a groove each) into the note sequence the engine plays, adding
 * fills and crashes as set in {@link Options}. Pure Java, no Android, so it is
 * unit tested on the build machine (LoopArrangerTest).
 */
final class LoopArranger {
    private LoopArranger() {}

    static final String[] SECTION_NAMES = { "Intro", "Verse", "Pre-chorus", "Chorus", "Bridge", "Solo", "Break", "Outro" };

    static final class Section {
        String name;
        int bars;
        String grooveId;

        Section(String name, int bars, String grooveId) {
            this.name = name;
            this.bars = bars;
            this.grooveId = grooveId;
        }

        Section copy() {
            return new Section(name, bars, grooveId);
        }
    }

    static final int FILL_SHORT = 0, FILL_LONG = 1, FILL_MIXED = 2;

    static final class Options {
        /** A fill every this many bars (0 = only where fillIntoSection asks). */
        int fillEvery = 4;
        /** Song mode: a fill in the last bar of each section, leading into the next. */
        boolean fillIntoSection = true;
        int fillLength = FILL_MIXED;
        /** Song mode: a crash on the first beat of each section. */
        boolean crashOnSection = true;
        /** A crash on the beat after each fill. */
        boolean crashAfterFill = true;
        /** Small random changes of timing and velocity, so it sounds less like a machine. */
        boolean humanize = true;
        /** Song mode: go round again at the end (else a final hit, then stop). */
        boolean repeat = true;
    }

    /** Where a section sits in the built sequence (for the "Verse · bar 3 of 8" display). */
    static final class Span {
        final String name, grooveTitle;
        final double startBeat;
        final int bars, beatsPerBar;

        Span(String name, String grooveTitle, double startBeat, int bars, int beatsPerBar) {
            this.name = name;
            this.grooveTitle = grooveTitle;
            this.startBeat = startBeat;
            this.bars = bars;
            this.beatsPerBar = beatsPerBar;
        }
    }

    static final class Built {
        float[] beats;
        byte[] notes, velocities;
        float lengthBeats;
        int beatsPerBar;
        boolean repeat;
        final List<Span> spans = new ArrayList<>();
        /** Bars (0-based, whole sequence) that end with a fill, and that start with a crash. */
        final List<Integer> fillBars = new ArrayList<>(), crashBars = new ArrayList<>();

        int size() {
            return beats.length;
        }

        /** The span playing at this beat, or null. */
        Span spanAt(double beat) {
            Span found = null;
            for (Span s : spans) if (beat + 1e-6 >= s.startBeat) found = s;
            return found;
        }
    }

    /** One bar to play: which groove bar, plus an optional fill and crash. */
    private static final class Bar {
        final Grooves.Groove groove;
        final int grooveBar;
        Grooves.Fill fill;
        boolean crash;

        Bar(Grooves.Groove groove, int grooveBar) {
            this.groove = groove;
            this.grooveBar = grooveBar;
        }
    }

    // ------------------------------------------------------------------ building

    /** Loop mode: one groove, repeated; with fills on, a phrase of fillEvery bars ending in a fill. */
    static Built loop(Grooves.Groove g, Options o) {
        int phrase = g.bars;
        boolean fills = o.fillEvery > 0 && !Grooves.fillsFor(g).isEmpty();
        if (fills) {
            phrase = Math.max(o.fillEvery, g.bars);
            phrase = ((phrase + g.bars - 1) / g.bars) * g.bars;
        }
        List<Bar> bars = new ArrayList<>();
        for (int i = 0; i < phrase; i++) bars.add(new Bar(g, i % g.bars));
        Random pick = new Random(phrase * 31L + g.id.hashCode());
        if (fills) {
            for (int i = 0; i < phrase; i++) {
                if ((i + 1) % o.fillEvery == 0) bars.get(i).fill = chooseFill(g, o.fillLength == FILL_LONG, o, pick);
            }
            // The loop comes round after the last fill: crash on its first bar.
            if (o.crashAfterFill) bars.get(0).crash = true;
        }
        Built b = render(bars, o, true);
        b.spans.add(new Span("Loop", g.title(), 0, phrase, g.beatsPerBar));
        return b;
    }

    /** Song mode: the sections in order, with fills and crashes. */
    static Built song(List<Section> sections, Options o) {
        List<Bar> bars = new ArrayList<>();
        List<Span> spans = new ArrayList<>();
        Random pick = new Random(7);
        double beat = 0;
        List<int[]> ranges = new ArrayList<>(); // {first bar, bar count}
        for (Section s : sections) {
            Grooves.Groove g = Grooves.byIdOrDefault(s.grooveId);
            int n = Math.max(1, s.bars);
            ranges.add(new int[] { bars.size(), n });
            spans.add(new Span(s.name, g.title(), beat, n, g.beatsPerBar));
            for (int i = 0; i < n; i++) bars.add(new Bar(g, i % g.bars));
            beat += n * g.beatsPerBar;
        }
        if (bars.isEmpty()) {
            Built b = render(bars, o, o.repeat);
            return b;
        }
        for (int si = 0; si < ranges.size(); si++) {
            int first = ranges.get(si)[0], n = ranges.get(si)[1];
            boolean hasNext = si + 1 < ranges.size() || o.repeat;
            for (int i = 0; i < n; i++) {
                Bar bar = bars.get(first + i);
                boolean last = i == n - 1;
                boolean phraseFill = o.fillEvery > 0 && (i + 1) % o.fillEvery == 0 && !(last && !hasNext);
                boolean sectionFill = last && hasNext && o.fillIntoSection;
                if (phraseFill || sectionFill) {
                    boolean longFill = o.fillLength == FILL_LONG || (o.fillLength == FILL_MIXED && sectionFill);
                    bar.fill = chooseFill(bar.groove, longFill, o, pick);
                }
            }
            if (o.crashOnSection && !bars.get(first).groove.id.equals("rest")) bars.get(first).crash = true;
        }
        if (o.crashAfterFill) {
            for (int i = 0; i < bars.size(); i++) {
                if (bars.get(i).fill == null) continue;
                int next = i + 1;
                if (next >= bars.size()) {
                    if (!o.repeat) continue;
                    next = 0;
                }
                if (!bars.get(next).groove.id.equals("rest")) bars.get(next).crash = true;
            }
        }
        Built b = render(bars, o, o.repeat);
        b.spans.addAll(spans);
        return b;
    }

    private static Grooves.Fill chooseFill(Grooves.Groove g, boolean longFill, Options o, Random pick) {
        List<Grooves.Fill> all = Grooves.fillsFor(g);
        List<Grooves.Fill> fit = new ArrayList<>();
        int longest = 0;
        for (Grooves.Fill f : all) {
            if (f.stepsPerBeat != g.stepsPerBeat || f.beats > g.beatsPerBar) continue;
            longest = Math.max(longest, f.beats);
        }
        for (Grooves.Fill f : all) {
            if (f.stepsPerBeat != g.stepsPerBeat || f.beats > g.beatsPerBar) continue;
            if (longFill ? f.beats == longest : f.beats <= 2) fit.add(f);
        }
        if (fit.isEmpty()) return null;
        return fit.get(pick.nextInt(fit.size()));
    }

    private static final int CRASH1 = 49, CRASH2 = 57, KICK = 36;

    private static boolean timekeeper(int note) {
        return note == 42 || note == 46 || note == 44 || note == 51 || note == 53;
    }

    private static Built render(List<Bar> bars, Options o, boolean repeat) {
        List<Grooves.Hit> out = new ArrayList<>();
        Built b = new Built();
        double beat = 0;
        int crashes = 0;
        for (int i = 0; i < bars.size(); i++) {
            Bar bar = bars.get(i);
            Grooves.Groove g = bar.groove;
            int bpb = g.beatsPerBar;
            double from = bar.grooveBar * bpb, to = from + bpb;
            double fillStart = bar.fill != null ? bpb - bar.fill.beats : bpb + 1;
            boolean kickOnOne = false;
            for (Grooves.Hit h : g.hits) {
                if (h.beat < from - 1e-9 || h.beat >= to - 1e-9) continue;
                double local = h.beat - from;
                if (local >= fillStart - 1e-6) continue;
                if (bar.crash && local < 0.01 && timekeeper(h.note)) continue;
                if (local < 0.01 && h.note == KICK) kickOnOne = true;
                out.add(new Grooves.Hit(beat + local, h.note, h.velocity));
            }
            if (bar.fill != null) {
                b.fillBars.add(i);
                for (Grooves.Hit h : bar.fill.hits) out.add(new Grooves.Hit(beat + fillStart + h.beat, h.note, h.velocity));
            }
            if (bar.crash) {
                b.crashBars.add(i);
                // Alternate crashes (crash 2 falls back to crash 1 on kits without one).
                out.add(new Grooves.Hit(beat, crashes++ % 2 == 0 ? CRASH1 : CRASH2, 118));
                if (!kickOnOne) out.add(new Grooves.Hit(beat, KICK, 110));
            }
            beat += bpb;
        }
        double length = beat;
        if (!repeat && !bars.isEmpty()) {
            // Ending: one big hit on the downbeat after the last bar, then stop.
            out.add(new Grooves.Hit(beat, CRASH1, 124));
            out.add(new Grooves.Hit(beat, KICK, 118));
            length = beat + 1;
        }
        if (length <= 0) length = 4;
        Random human = new Random(1234567);
        b.beats = new float[out.size()];
        b.notes = new byte[out.size()];
        b.velocities = new byte[out.size()];
        for (int i = 0; i < out.size(); i++) {
            Grooves.Hit h = out.get(i);
            double t = h.beat;
            int v = h.velocity;
            if (o.humanize) {
                // About +/-3 ms at 100 BPM and +/-6 % velocity; never before the start.
                t = Math.max(0, t + human.nextGaussian() * 0.004);
                v = (int) Math.round(v * (1 + human.nextGaussian() * 0.06));
            }
            b.beats[i] = (float) Math.min(t, length - 1e-3);
            b.notes[i] = (byte) h.note;
            b.velocities[i] = (byte) Math.max(1, Math.min(127, v));
        }
        b.lengthBeats = (float) length;
        b.beatsPerBar = bars.isEmpty() ? 4 : bars.get(0).groove.beatsPerBar;
        b.repeat = repeat;
        return b;
    }

    // ------------------------------------------------------------------ song templates

    static final String[] TEMPLATE_NAMES = { "Verse 8 / chorus 4", "Pop song", "12-bar blues", "Jazz head" };

    static List<Section> template(int index) {
        List<Section> s = new ArrayList<>();
        switch (index) {
            case 1:
                s.add(new Section("Intro", 4, "hats8"));
                s.add(new Section("Verse", 8, "pop16"));
                s.add(new Section("Pre-chorus", 4, "rock8"));
                s.add(new Section("Chorus", 8, "rockride"));
                s.add(new Section("Verse", 8, "pop16"));
                s.add(new Section("Pre-chorus", 4, "rock8"));
                s.add(new Section("Chorus", 8, "rockride"));
                s.add(new Section("Bridge", 4, "rockhalf"));
                s.add(new Section("Chorus", 8, "rockopen"));
                s.add(new Section("Outro", 4, "rockride"));
                break;
            case 2:
                s.add(new Section("Verse", 12, "shuffle"));
                s.add(new Section("Solo", 12, "shuffleride"));
                break;
            case 3:
                s.add(new Section("Intro", 8, "swing"));
                s.add(new Section("Verse", 32, "swing"));
                s.add(new Section("Solo", 32, "swing"));
                s.add(new Section("Outro", 8, "swing"));
                break;
            default:
                s.add(new Section("Verse", 8, "rock8"));
                s.add(new Section("Chorus", 4, "rockride"));
                break;
        }
        return s;
    }
}
