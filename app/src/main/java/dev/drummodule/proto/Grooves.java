package dev.drummodule.proto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The drum loop library (Loops tab): grooves and fills, written for this app
 * as step grids (no third-party MIDI files, so nothing to license).
 *
 * <p>A pattern line is an instrument code and a step string, one character per
 * step: {@code X} accent, {@code x} normal, {@code o} soft, {@code g} ghost,
 * {@code -} rest. Spaces and {@code |} are ignored (bar and beat marks for
 * readability). Notes are the app's internal pad notes (General MIDI drum
 * notes), so each kit's note map applies when they play.
 */
final class Grooves {
    private Grooves() {}

    /** Instrument codes and the app (GM) notes they play. */
    static final Map<String, Integer> NOTES = new LinkedHashMap<>();
    static {
        NOTES.put("K", 36);  // kick
        NOTES.put("S", 38);  // snare
        NOTES.put("R", 37);  // cross-stick (rim click)
        NOTES.put("CL", 39); // hand clap
        NOTES.put("H", 42);  // closed hi-hat
        NOTES.put("O", 46);  // open hi-hat
        NOTES.put("P", 44);  // hi-hat pedal (foot chick)
        NOTES.put("Y", 51);  // ride
        NOTES.put("B", 53);  // ride bell
        NOTES.put("C", 49);  // crash 1
        NOTES.put("C2", 57); // crash 2
        NOTES.put("T1", 48); // high tom
        NOTES.put("T2", 45); // mid tom
        NOTES.put("F", 43);  // floor tom
    }

    static int velocity(char c) {
        switch (c) {
            case 'X': return 118;
            case 'x': return 94;
            case 'o': return 70;
            case 'g': return 38;
            default: return 0;
        }
    }

    /** One note of a pattern, in beats from the pattern's start. */
    static final class Hit {
        final double beat;
        final int note, velocity;

        Hit(double beat, int note, int velocity) {
            this.beat = beat;
            this.note = note;
            this.velocity = velocity;
        }
    }

    /** Which fill set suits a groove. */
    enum FillKind { STRAIGHT, TRIPLET, JAZZ, NONE }

    static final class Groove {
        final String id, style, name, feel;
        final int beatsPerBar, stepsPerBeat, bars, bpm;
        /** Delay of the off-beat eighth (step 2 of 4, or the "&" in 8th grids), in beats; 1/6 = triplet swing. */
        final double swing8;
        /** Delay of every odd 16th, in beats; 1/12 = triplet 16th swing. */
        final double swing16;
        final FillKind fills;
        final List<Hit> hits;

        Groove(String id, String style, String name, String feel, int beatsPerBar, int stepsPerBeat, int bpm,
                double swing8, double swing16, FillKind fills, String... lines) {
            this.id = id;
            this.style = style;
            this.name = name;
            this.feel = feel;
            this.beatsPerBar = beatsPerBar;
            this.stepsPerBeat = stepsPerBeat;
            this.bpm = bpm;
            this.swing8 = swing8;
            this.swing16 = swing16;
            this.fills = fills;
            int steps = 0;
            for (String l : lines) steps = Math.max(steps, cleanSteps(l).length());
            int perBar = beatsPerBar * stepsPerBeat;
            this.bars = Math.max(1, (steps + perBar - 1) / perBar);
            this.hits = parse(lines, stepsPerBeat, swing8, swing16);
        }

        double lengthBeats() {
            return bars * beatsPerBar;
        }

        String title() {
            return style + " · " + name;
        }
    }

    static final class Fill {
        final int beats, stepsPerBeat;
        final List<Hit> hits; // from the fill's start

        Fill(int beats, int stepsPerBeat, String... lines) {
            this.beats = beats;
            this.stepsPerBeat = stepsPerBeat;
            this.hits = parse(lines, stepsPerBeat, 0, 0);
        }
    }

    // ------------------------------------------------------------------ parsing

    private static String cleanSteps(String line) {
        int sp = line.indexOf(' ');
        String steps = sp < 0 ? "" : line.substring(sp + 1);
        return steps.replace(" ", "").replace("|", "");
    }

    static String code(String line) {
        int sp = line.indexOf(' ');
        return sp < 0 ? line : line.substring(0, sp);
    }

    static List<Hit> parse(String[] lines, int stepsPerBeat, double swing8, double swing16) {
        List<Hit> out = new ArrayList<>();
        for (String line : lines) {
            Integer note = NOTES.get(code(line));
            if (note == null) throw new IllegalArgumentException("Unknown instrument in: " + line);
            String steps = cleanSteps(line);
            for (int i = 0; i < steps.length(); i++) {
                int v = velocity(steps.charAt(i));
                if (v == 0) continue;
                int inBeat = i % stepsPerBeat;
                double beat = i / (double) stepsPerBeat;
                if (stepsPerBeat == 4) {
                    // 8th swing moves the "&" later; the 16ths either side of it
                    // keep their place within each (now uneven) half of the beat.
                    double whole = Math.floor(beat), f = beat - whole;
                    double mid = 0.5 + swing8;
                    f = f < 0.5 ? f / 0.5 * mid : mid + (f - 0.5) / 0.5 * (1 - mid);
                    beat = whole + f;
                    if ((inBeat & 1) == 1) beat += swing16;
                } else if (stepsPerBeat == 2 && inBeat == 1) {
                    beat += swing8;
                }
                out.add(new Hit(beat, note, v));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ library

    private static final double TRIPLET8 = 1.0 / 6.0;   // "&" on the third triplet
    private static final double LIGHT8 = 0.09;          // lazy, not full triplet

    static final List<Groove> ALL = new ArrayList<>();

    private static void add(Groove g) {
        ALL.add(g);
    }

    static {
        // --- Rock ---
        add(new Groove("rock8", "Rock", "Straight 8ths", "Hi-hat 8ths, backbeat on 2 and 4", 4, 4, 112, 0, 0,
                FillKind.STRAIGHT,
                "H X-o-X-o-X-o-X-o-",
                "S ----X-------X---",
                "K X-------X-X-----"));
        add(new Groove("rockride", "Rock", "Ride chorus", "Ride 8ths, pushier kick; a lift for choruses", 4, 4, 112, 0, 0,
                FillKind.STRAIGHT,
                "Y X-o-X-o-X-o-X-o-",
                "S ----X-------X---",
                "K X-----x-X-X---x-"));
        add(new Groove("rockopen", "Rock", "Open hats", "Washy half-open hats on every beat, 8th kick", 4, 4, 120, 0, 0,
                FillKind.STRAIGHT,
                "O X---x---X---x---",
                "H --o---o---o---o-",
                "S ----X-------X---",
                "K X-x-----X-x-----"));
        add(new Groove("rockhalf", "Rock", "Half-time", "Snare on 3: big and slow", 4, 4, 140, 0, 0,
                FillKind.STRAIGHT,
                "H X-o-X-o-X-o-X-o-",
                "S --------X-------",
                "K X-----x---X-----"));
        add(new Groove("floortom", "Rock", "Floor tom drive", "Floor tom 8ths instead of hats", 4, 4, 120, 0, 0,
                FillKind.STRAIGHT,
                "F X-o-X-o-X-o-X-o-",
                "S ----X-------X---",
                "K X--x--x-X--x----"));
        add(new Groove("punk", "Rock", "Punk skate beat", "Kick on the beat, snare on every &", 4, 4, 180, 0, 0,
                FillKind.STRAIGHT,
                "H X---X---X---X---",
                "S --X---X---X---X-",
                "K X---X---X---X---"));
        add(new Groove("metal", "Rock", "Metal double kick", "16th kicks under a ride", 4, 4, 150, 0, 0,
                FillKind.STRAIGHT,
                "Y X---X---X---X---",
                "S ----X-------X---",
                "K xxxxxxxxxxxxxxxx"));
        // --- Pop ---
        add(new Groove("pop16", "Pop", "16th hats", "Even 16ths on the hat, syncopated kick", 4, 4, 100, 0, 0,
                FillKind.STRAIGHT,
                "H XoxoXoxoXoxoXoxo",
                "S ----X-------X---",
                "K X-----x-X-----x-"));
        add(new Groove("disco", "Pop", "Four on the floor", "Disco/dance: kick every beat, open hats on the &", 4, 4, 120, 0, 0,
                FillKind.STRAIGHT,
                "H x---x---x---x---",
                "O --X---X---X---X-",
                "S ----X-------X---",
                "K X---X---X---X---"));
        add(new Groove("ballad", "Pop", "Ballad", "Soft 8ths, cross-stick on 2 and 4", 4, 4, 72, 0, 0,
                FillKind.STRAIGHT,
                "H o-g-o-g-o-g-o-g-",
                "R ----X-------X---",
                "K X-------X-o-----"));
        add(new Groove("motown", "Pop", "Motown", "Busy quarter-note snare pulse, accented 2 and 4", 4, 4, 128, 0, 0,
                FillKind.STRAIGHT,
                "H X-o-X-o-X-o-X-o-",
                "S o---X---o---X---",
                "K X-x---x-X-x---x-"));
        // --- Funk / hip-hop ---
        add(new Groove("funk", "Funk", "16th funk", "Ghost notes on the snare, broken kick", 4, 4, 100, 0, 0,
                FillKind.STRAIGHT,
                "H XoxoXoxoXoxoXoxo",
                "S ----X--g-g--X--g",
                "K X--x--x---X--x--"));
        add(new Groove("funkopen", "Funk", "Open-hat funk", "Open hat on the & of 4, two-bar kick", 4, 4, 96, 0, 0,
                FillKind.STRAIGHT,
                "H X-x-X-x-X-x-X--- | X-x-X-x-X-x-X---",
                "O --------------X- | --------------X-",
                "S ----X--g-g--X--- | -g--X--g-g--X--g",
                "K X-x-------X-x--- | X-x---x---X-----"));
        add(new Groove("boombap", "Hip-hop", "Boom bap", "Lazy swung 16ths, head-nod kick", 4, 4, 90, 0, 1.0 / 16.0,
                FillKind.STRAIGHT,
                "H x-o-x-o-x-o-x-ox",
                "S ----X-------X---",
                "K X------x-xX-----"));
        add(new Groove("halftimeshuffle", "Hip-hop", "Half-time shuffle", "Triplet ghosts around a snare on 3", 4, 3, 80, 0, 0,
                FillKind.TRIPLET,
                "H X-xX-xX-xX-x",
                "S -g---g--X-g-",
                "K X----x---x--"));
        // --- Blues / shuffle (12/8: three steps per beat) ---
        add(new Groove("shuffle", "Blues", "Shuffle", "12/8 shuffle: long-short hats", 4, 3, 96, 0, 0,
                FillKind.TRIPLET,
                "H X-oX-oX-oX-o",
                "S ---X-----X--",
                "K X-----X-----"));
        add(new Groove("slowblues", "Blues", "Slow 12/8", "All three triplets on the hat, slow blues", 4, 3, 60, 0, 0,
                FillKind.TRIPLET,
                "H XooXooXooXoo",
                "S ---X-----X--",
                "K X-----X--o--"));
        add(new Groove("shuffleride", "Blues", "Ride shuffle", "Shuffle on the ride, for choruses and solos", 4, 3, 100, 0, 0,
                FillKind.TRIPLET,
                "Y X-xX-xX-xX-x",
                "S ---X-----X--",
                "K X--o--X--o--"));
        // --- Jazz ---
        add(new Groove("swing", "Jazz", "Medium swing", "Ride ding-ding-a-ding, hat foot on 2 and 4", 4, 3, 140, 0, 0,
                FillKind.JAZZ,
                "Y X--X-xX--X-x",
                "P ---X-----X--",
                "K g--g--g--g--"));
        add(new Groove("jazzwaltz", "Jazz", "Jazz waltz", "3/4 swing ride", 3, 3, 150, 0, 0,
                FillKind.JAZZ,
                "Y X--X-xX--",
                "P ---X--X--",
                "K g--------"));
        // --- Latin / world ---
        add(new Groove("bossa", "Latin", "Bossa nova", "Cross-stick clave over a steady bass drum", 4, 4, 130, 0, 0,
                FillKind.STRAIGHT,
                "H o-o-o-o-o-o-o-o- | o-o-o-o-o-o-o-o-",
                "R X--X--X---X--X-- | --X--X----X--X--",
                "K X--xX--xX--xX--x | X--xX--xX--xX--x"));
        add(new Groove("onedrop", "Reggae", "One drop", "Kick and cross-stick on 3 only, swung hats", 4, 4, 76, TRIPLET8, 0,
                FillKind.STRAIGHT,
                "H x-o-x-o-x-o-x-o-",
                "R --------X-------",
                "K --------X-------"));
        add(new Groove("country", "Country", "Train beat", "Snare 16ths with accents, kick on 1 and 3", 4, 4, 150, 0, 0,
                FillKind.STRAIGHT,
                "S gxgXgxgXgxgXgxgX",
                "K X-------X-------"));
        add(new Groove("twostep", "Country", "Two-step", "Boom-chick: cross-stick backbeat, lazy 8ths", 4, 4, 110, LIGHT8 / 2, 0,
                FillKind.STRAIGHT,
                "H x-o-x-o-x-o-x-o-",
                "R ----X-------X---",
                "K X-------X-------"));
        add(new Groove("waltz", "Pop", "Waltz", "3/4: kick on 1, hats and snare on 2 and 3", 3, 4, 120, 0, 0,
                FillKind.STRAIGHT,
                "H X-o-x-o-x-o-",
                "S ----o---o---",
                "K X-----------"));
        // --- Utility ---
        add(new Groove("hats8", "Utility", "Hats only", "Just 8th-note hats, for intros or quiet bits", 4, 4, 100, 0, 0,
                FillKind.NONE,
                "H X-o-X-o-X-o-X-o-"));
        add(new Groove("quarters", "Utility", "Quarter-note pulse", "Kick and hat-foot quarters, the barest backing", 4, 4, 100, 0, 0,
                FillKind.NONE,
                "P x---x---x---x---",
                "K X-------X-------"));
        add(new Groove("rest", "Utility", "Silence (break)", "Nothing plays: a stop or a solo break", 4, 4, 100, 0, 0,
                FillKind.NONE));
    }

    static Groove byId(String id) {
        for (Groove g : ALL) if (g.id.equals(id)) return g;
        return null;
    }

    static Groove byIdOrDefault(String id) {
        Groove g = id == null ? null : byId(id);
        return g != null ? g : ALL.get(0);
    }

    // ------------------------------------------------------------------ fills

    /** Straight (16th-grid) fills, shortest first. */
    static final List<Fill> STRAIGHT_FILLS = new ArrayList<>();
    /** Triplet (12/8 grid) fills. */
    static final List<Fill> TRIPLET_FILLS = new ArrayList<>();
    /** Light jazz fills (triplet grid). */
    static final List<Fill> JAZZ_FILLS = new ArrayList<>();

    static {
        // 1 beat
        STRAIGHT_FILLS.add(new Fill(1, 4, "S oxxX"));
        STRAIGHT_FILLS.add(new Fill(1, 4, "T1 Xx--", "F --XX"));
        // 2 beats
        STRAIGHT_FILLS.add(new Fill(2, 4, "S goxxoxXX", "K X-------"));
        STRAIGHT_FILLS.add(new Fill(2, 4, "S Xx------", "T1 --Xx----", "T2 ----Xx--", "F ------XX", "K X-------"));
        STRAIGHT_FILLS.add(new Fill(2, 4, "S X-X-----", "T1 ----X---", "F ------X-", "K X---X---"));
        // 4 beats (a whole bar)
        STRAIGHT_FILLS.add(new Fill(4, 4,
                "S X-xxX-xx--------", "T1 --------Xx------", "T2 ----------Xx----", "F ------------XxXX",
                "K X-------X-------"));
        STRAIGHT_FILLS.add(new Fill(4, 4, "S gxgxoxoxxXxXXXXX", "K X---X---X---X---"));
        STRAIGHT_FILLS.add(new Fill(4, 4,
                "T1 X-X-------------", "T2 ----X-X---------", "F --------X-X-X-X-", "S ------------X-X-",
                "K X---X---X---X---"));

        TRIPLET_FILLS.add(new Fill(1, 3, "S oxX"));
        TRIPLET_FILLS.add(new Fill(2, 3, "S xxX---", "T1 ---Xx-", "F -----X", "K X-----"));
        TRIPLET_FILLS.add(new Fill(2, 3, "S goxxxX", "K X--X--"));
        TRIPLET_FILLS.add(new Fill(4, 3, "S XxxXxx------", "T1 ------Xx----", "T2 --------xX--", "F ----------XX",
                "K X--X--X--X--"));
        TRIPLET_FILLS.add(new Fill(4, 3, "S gggoooxxxXXX", "K X-----X-----"));

        JAZZ_FILLS.add(new Fill(1, 3, "S --x", "Y X--"));
        JAZZ_FILLS.add(new Fill(2, 3, "S x-xX-x", "K ---X--", "Y X-----"));
        JAZZ_FILLS.add(new Fill(2, 3, "S -gx-gX", "K X-----", "P ---X--"));
        JAZZ_FILLS.add(new Fill(4, 3, "S X--x-X--x-xX", "K --X-----X---", "Y X-----------"));
        JAZZ_FILLS.add(new Fill(4, 3, "S x-xx-xx-x---", "T1 ---------xX-", "F -----------X", "P ---X-----X--"));
    }

    static List<Fill> fillsFor(Groove g) {
        switch (g.fills) {
            case TRIPLET: return TRIPLET_FILLS;
            case JAZZ: return JAZZ_FILLS;
            case NONE: return new ArrayList<>();
            default: return STRAIGHT_FILLS;
        }
    }

    /** Distinct style names in library order. */
    static List<String> styles() {
        List<String> s = new ArrayList<>();
        for (Groove g : ALL) if (!s.contains(g.style)) s.add(g.style);
        return s;
    }
}
