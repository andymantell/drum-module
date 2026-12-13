package dev.drummodule.proto;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Built-in pad maps: each module's factory-default MIDI note per pad zone,
 * translated to the General MIDI drum note that most SFZ kits use.
 *
 * Rules for adding a module:
 *  - The module notes must come from the manufacturer's own documentation,
 *    cited in {@code source}. No guesses: leave a module out if it has no source.
 *  - Targets follow one policy, so every preset behaves the same:
 *      * zones that already are a GM drum note keep it (kick 36, snare 38,
 *        rim shot 40, cross-stick 37, toms, 42/44/46 hi-hat, 49/57 crash, 51 ride, 53 bell);
 *      * tom rims play their tom's head note (GM has no tom rim, and the
 *        Roland-style rim notes 39/50/47/58 are other GM sounds);
 *      * cymbal edges/cups play their cymbal's bow note, hi-hat edges play the
 *        open/closed bow note (GM has no edge zones);
 *      * notes GM has no sound for (half-open, foot splash, extra crash) are
 *        marked "our choice" in their label.
 *  - The hi-hat pedal is expected on CC4 (0 = open, 127 = closed), which all
 *    sourced modules here use or don't send at all. Modules that use another
 *    CC need the Learn wizard (or a ccFrom value here).
 */
final class MidiPresets {
    private MidiPresets() {}

    static final class Zone {
        final String label;
        final int padNote;
        final int kitNote;
        // >= 0: hi-hat split. kitNote plays with the pedal open, closedKitNote with it closed.
        final int closedKitNote;

        Zone(String label, int padNote, int kitNote, int closedKitNote) {
            this.label = label;
            this.padNote = padNote;
            this.kitNote = kitNote;
            this.closedKitNote = closedKitNote;
        }
    }

    static final class Preset {
        final String name;
        final String source;
        final List<Zone> zones;

        Preset(String name, String source, List<Zone> zones) {
            this.name = name;
            this.source = source;
            this.zones = Collections.unmodifiableList(zones);
        }

        @Override
        public String toString() {
            return name;
        }
    }

    private static final class B {
        final List<Zone> z = new ArrayList<>();

        B add(String label, int pad, int kit) {
            z.add(new Zone(label, pad, kit, -1));
            return this;
        }

        B split(String label, int pad, int openKit, int closedKit) {
            z.add(new Zone(label, pad, openKit, closedKit));
            return this;
        }
    }

    // Shared Roland V-Drums layout. Each preset below lists only the zones its
    // own source page lists.
    private static B rolandCore(B b, boolean tomRims) {
        b.add("Kick", 36, 36)
                .add("Snare head", 38, 38)
                .add("Snare rim", 40, 40)
                .add("Snare cross-stick", 37, 37)
                .add("Tom 1 head", 48, 48)
                .add("Tom 2 head", 45, 45)
                .add("Tom 3 head", 43, 43);
        if (tomRims) {
            b.add("Tom 1 rim", 50, 48)
                    .add("Tom 2 rim", 47, 45)
                    .add("Tom 3 rim", 58, 43);
        }
        return b.add("Hi-hat open bow", 46, 46)
                .add("Hi-hat open edge", 26, 46)
                .add("Hi-hat closed bow", 42, 42);
    }

    private static B rolandCymbals(B b) {
        return b.add("Hi-hat pedal", 44, 44)
                .add("Crash 1 bow", 49, 49)
                .add("Crash 1 edge", 55, 49)
                .add("Crash 2 bow", 57, 57)
                .add("Crash 2 edge", 52, 57)
                .add("Ride bow", 51, 51)
                .add("Ride edge", 59, 51)
                .add("Ride bell", 53, 53);
    }

    private static B alesisNitro(B b) {
        return b.add("Kick", 36, 36)
                .add("Snare", 38, 38)
                .add("Snare rim", 40, 40)
                .add("Tom 1", 48, 48)
                .add("Tom 1 rim", 50, 48)
                .add("Tom 2", 45, 45)
                .add("Tom 2 rim", 47, 45)
                .add("Tom 3", 43, 43)
                .add("Tom 3 rim", 58, 43)
                .add("Tom 4", 41, 41)
                .add("Tom 4 rim", 39, 41)
                .add("Ride", 51, 51)
                .add("Crash 1", 49, 49)
                .add("Crash 2", 57, 57)
                .add("Hi-hat open", 46, 46)
                .add("Hi-hat half-open (our choice: Open Hi-Hat)", 23, 46)
                .add("Hi-hat closed", 42, 42)
                .add("Hi-hat pedal", 44, 44)
                .add("Hi-hat splash (our choice: Open Hi-Hat)", 21, 46);
    }

    static final List<Preset> ALL;
    /** Applied on first run: Andy's kit. */
    static final Preset DEFAULT;

    static {
        List<Preset> p = new ArrayList<>();

        p.add(new Preset("None (pads play their own notes)", "", new ArrayList<>()));

        p.add(new Preset("ATV xD3 (EXS series) - from kit files, unconfirmed",
                "ATV publishes no MIDI note list for the xD3. These notes are the per-pad noteNum "
                        + "values stored in xD3 kit files, identical in a kit exported from Andy's module "
                        + "and ATV's add-on kits (andymantell/ATV-EXS-5-kit-spec, SPEC.md section 6.1). "
                        + "That the module's MIDI out sends the same notes is not yet confirmed: run "
                        + "Learn my module to check. The xD3 uses one bow note (46) at every pedal "
                        + "position, so 46 and 26 switch open/closed by CC4; if the pedal sends a "
                        + "different CC, use Learn my module instead.",
                new B().add("Kick", 36, 36)
                        .add("Snare head", 38, 38)
                        .add("Snare rim", 40, 40)
                        .add("Snare cross-stick", 37, 37)
                        .add("Tom 1", 48, 48)
                        .add("Tom 2", 45, 45)
                        .add("Tom 3", 43, 43)
                        .split("Hi-hat bow (open/closed by pedal)", 46, 46, 42)
                        .split("Hi-hat edge (open/closed by pedal)", 26, 46, 42)
                        .add("Hi-hat foot", 44, 44)
                        .add("Crash bow", 49, 49)
                        .add("Crash edge", 55, 49)
                        .add("Ride bow", 51, 51)
                        .add("Ride edge", 59, 51)
                        .add("Ride bell", 53, 53)
                        .add("Crash 2 bow", 57, 57)
                        .add("Crash 2 edge", 52, 57).z));

        p.add(new Preset("Roland TD-07",
                "Roland support: \"TD-07: Default MIDI Note Map\" "
                        + "https://support.roland.com/hc/en-us/articles/24553430488091",
                rolandCymbals(rolandCore(new B(), false)
                        .add("Hi-hat closed edge", 22, 42)).z));

        p.add(new Preset("Roland TD-17 (TD-17KV2 page)",
                "Roland support: \"TD-17KV2: Default MIDI Note Map\" "
                        + "https://support.roland.com/hc/en-us/articles/39437297510683",
                rolandCymbals(rolandCore(new B(), true)
                        .add("Hi-hat closed edge", 22, 42)).z));

        p.add(new Preset("Roland TD-25",
                "Roland support: \"TD-25: Default MIDI Note Number Map\" "
                        + "https://support.roland.com/hc/en-us/articles/115000201706 "
                        + "(lists no hi-hat closed edge note)",
                rolandCymbals(rolandCore(new B(), true)).z));

        p.add(new Preset("Roland TD-27",
                "Roland support: \"TD-27: Default MIDI Note Map\" "
                        + "https://support.roland.com/hc/en-us/articles/4407474950811",
                rolandCymbals(rolandCore(new B(), true)
                        .add("Hi-hat closed edge", 22, 42)).z));

        p.add(new Preset("Roland V71",
                "Roland support: \"V71: Default MIDI Note Map\" "
                        + "https://support.roland.com/hc/en-us/articles/34415345433627",
                rolandCymbals(rolandCore(new B(), true)
                        .add("Hi-hat closed edge", 22, 42)
                        .add("Tom 4 head", 41, 41)
                        .add("Tom 4 rim", 39, 41)).z));

        p.add(new Preset("Alesis Nitro / Nitro Max / Nitro Ultimate",
                "Alesis user guides, \"Pad MIDI Note Numbers\": Nitro Drum Module v1.2 "
                        + "(alesis.com), Nitro Ultimate Drum Module v1.1 section 5.2 (cdn.inmusicbrands.com), "
                        + "Nitro Max Kit section 5.2 (manualowl.com copy)",
                alesisNitro(new B()).z));

        p.add(new Preset("Alesis Nitro Ultimate XL",
                "Alesis \"Nitro Ultimate XL Drum Module User Guide v1.0\" section 5.2 "
                        + "(cdn.inmusicbrands.com). Its hi-hat pedal movement is sent as aftertouch, not CC4.",
                alesisNitro(new B())
                        .add("Ride rim", 59, 51)
                        .add("Ride bell", 53, 53)
                        .add("Crash 1 rim", 55, 49)
                        .add("Crash 2 rim", 52, 57)
                        .add("Hi-hat open rim", 26, 46)
                        .add("Hi-hat closed rim", 22, 42).z));

        p.add(new Preset("Alesis DM7X",
                "Alesis \"DM7X Module User Guide\" rev B, Appendix \"Pad MIDI Note Numbers\" "
                        + "https://www.alesis.com/rscdn/912/documents/dm7x_module___user_guide___revb.pdf",
                alesisNitro(new B()).z));

        p.add(new Preset("Alesis Command",
                "Alesis \"Command Drum Module User Guide v1.4M\", \"Default Trigger MIDI Note Assignments\" "
                        + "https://www.alesis.com/rscdn/1867/documents/Command%20Drum%20Module%20-%20User%20Guide%20-%20v1.4M.pdf",
                new B().add("Kick", 36, 36)
                        .add("Snare center", 38, 38)
                        .add("Snare rim", 40, 40)
                        .add("Tom 1 center", 48, 48)
                        .add("Tom 1 rim", 50, 48)
                        .add("Tom 2 center", 45, 45)
                        .add("Tom 2 rim", 47, 45)
                        .add("Tom 3 center", 43, 43)
                        .add("Tom 3 rim", 58, 43)
                        .add("Tom 4 center", 41, 41)
                        .add("Tom 4 rim", 39, 41)
                        .add("Ride bow", 51, 51)
                        .add("Ride edge", 59, 51)
                        .add("Ride bell", 53, 53)
                        .add("Crash 1", 49, 49)
                        .add("Crash 1 edge", 55, 49)
                        .add("Crash 2", 57, 57)
                        .add("Crash 2 edge", 52, 57)
                        .add("Hi-hat open", 46, 46)
                        .add("Hi-hat closed", 42, 42)
                        .add("Hi-hat pedal", 44, 44)
                        .add("Hi-hat splash (our choice: Open Hi-Hat)", 21, 46).z));

        p.add(new Preset("Alesis Crimson III",
                "Alesis \"Crimson III Drum Module User Guide v1.0\" section 4.2.2 p.18 "
                        + "(cdn.inmusicbrands.com/alesis/crimsonIII/)",
                new B().add("Kick", 36, 36)
                        .add("Snare head", 38, 38)
                        .add("Snare cross-stick", 37, 37)
                        .add("Snare rim", 40, 40)
                        .add("Tom 1 head", 48, 48)
                        .add("Tom 1 rim", 50, 48)
                        .add("Tom 2 head", 45, 45)
                        .add("Tom 2 rim", 47, 45)
                        .add("Tom 3 head", 43, 43)
                        .add("Tom 3 rim", 58, 43)
                        .add("Tom 4 head", 41, 41)
                        .add("Tom 4 rim", 39, 41)
                        .add("Ride bow", 51, 51)
                        .add("Ride edge", 59, 51)
                        .add("Ride bell", 53, 53)
                        .add("Crash 1 bow", 49, 49)
                        .add("Crash 1 edge", 55, 49)
                        .add("Crash 2 bow", 57, 57)
                        .add("Crash 2 edge", 52, 57)
                        .add("Hi-hat bow open", 46, 46)
                        .add("Hi-hat bow closed", 42, 42)
                        .add("Hi-hat edge open", 26, 46)
                        .add("Hi-hat edge closed", 22, 42)
                        .add("Hi-hat pedal", 44, 44)
                        .add("Hi-hat splash (our choice: Open Hi-Hat)", 21, 46).z));

        p.add(new Preset("Millenium MPS-1000",
                "Thomann \"Millenium MPS-1000 E-Drum Module User Manual\" section 11.4 \"MIDI note list\" p.44 "
                        + "https://images.static-thomann.de/pics/atg/atgdata/document/manual/c_511732_528678_v2_r4_en_online.pdf",
                new B().add("Kick", 36, 36)
                        .add("Snare head", 38, 38)
                        .add("Snare cross-stick", 37, 37)
                        .add("Snare rim", 40, 40)
                        .add("Tom 1 head", 48, 48)
                        .add("Tom 1 rim", 50, 48)
                        .add("Tom 2 head", 45, 45)
                        .add("Tom 2 rim", 47, 45)
                        .add("Tom 3 head", 43, 43)
                        .add("Tom 3 rim", 58, 43)
                        .add("Ext head", 41, 41)
                        .add("Ext rim", 39, 41)
                        .add("Crash 1 bow", 49, 49)
                        .add("Crash 1 edge", 55, 49)
                        .add("Crash 2 bow", 57, 57)
                        .add("Crash 2 edge", 52, 57)
                        .add("Hi-hat open", 46, 46)
                        .add("Hi-hat closed", 42, 42)
                        .add("Hi-hat half-open (our choice: Open Hi-Hat)", 23, 46)
                        .add("Hi-hat pedal chick", 44, 44)
                        .add("Hi-hat pedal splash (our choice: Open Hi-Hat)", 21, 46)
                        .add("Ride bow", 51, 51)
                        .add("Ride bell", 53, 53)
                        .add("Ride edge", 59, 51).z));

        p.add(new Preset("Simmons SD500",
                "Simmons \"SD500 Owner's Manual\", \"Pad MIDI Note assignments\" p.26 "
                        + "https://simmonsdrums.net/wp-content/uploads/2022/09/Simmons-SD500-Manual.pdf",
                new B().add("Kick", 36, 36)
                        .add("Snare center", 38, 38)
                        .add("Snare rim", 40, 40)
                        .add("Tom 1", 48, 48)
                        .add("Tom 2", 45, 45)
                        .add("Tom 3", 43, 43)
                        .add("Hi-hat open", 46, 46)
                        .add("Hi-hat closed", 42, 42)
                        .add("Hi-hat pedal", 44, 44)
                        .add("Crash", 49, 49)
                        .add("Ride", 51, 51).z));

        p.add(new Preset("Simmons SD1200 / SD1250",
                "Simmons \"SD1200 Owner's Manual\" and \"SD1250 Owner's Manual\", Appendix \"MIDI Note Assignments\" "
                        + "(simmonsdrums.net/wp-content/uploads/2022/09/Simmons-SD1200-Manual-1.pdf, "
                        + "Simmons-SD1250-Manual.pdf). SD1250 hi-hat pedal: CC4 by default.",
                new B().add("Kick", 36, 36)
                        .add("Snare", 38, 38)
                        .add("Snare rim shot", 40, 40)
                        .add("Tom 1", 48, 48)
                        .add("Tom 1 rim", 50, 48)
                        .add("Tom 2", 45, 45)
                        .add("Tom 2 rim", 47, 45)
                        .add("Tom 3", 43, 43)
                        .add("Tom 3 rim", 58, 43)
                        .add("Tom 4", 41, 41)
                        .add("Tom 4 rim", 39, 41)
                        .add("Hi-hat pedal", 44, 44)
                        .add("Hi-hat closed bow", 42, 42)
                        .add("Hi-hat open bow", 46, 46)
                        .add("Hi-hat closed edge", 22, 42)
                        .add("Hi-hat open edge", 26, 46)
                        .add("Hi-hat half-open bow (our choice: Open Hi-Hat)", 86, 46)
                        .add("Hi-hat half-open edge (our choice: Open Hi-Hat)", 24, 46)
                        .add("Hi-hat splash (our choice: Open Hi-Hat)", 85, 46)
                        .add("Crash 1 bow", 49, 49)
                        .add("Crash 1 edge", 55, 49)
                        .add("Crash 2 bow", 57, 57)
                        .add("Crash 2 edge", 52, 57)
                        .add("Ride bow", 51, 51)
                        .add("Ride edge", 59, 51)
                        .add("Ride bell", 53, 53).z));

        p.add(new Preset("Simmons Titan 50",
                "Simmons \"Titan 50 Owner's Manual\", \"MIDI Note Defaults\" p.28 "
                        + "https://simmonsdrums.net/wp-content/uploads/2022/09/Simmons-Titan-50-Manual.pdf. "
                        + "Hi-hat pedal: CC4. The manual itself suggests playing half-open as open.",
                new B().add("Kick", 36, 36)
                        .add("Snare center", 38, 38)
                        .add("Snare rim", 40, 40)
                        .add("Tom 1", 48, 48)
                        .add("Tom 2", 45, 45)
                        .add("Tom 3", 43, 43)
                        .add("Tom 4", 41, 41)
                        .add("Hi-hat open", 46, 46)
                        .add("Hi-hat closed", 42, 42)
                        .add("Hi-hat pedal", 44, 44)
                        .add("Hi-hat splash (our choice: Open Hi-Hat)", 85, 46)
                        .add("Hi-hat semi-open (Open Hi-Hat, as the manual suggests)", 86, 46)
                        .add("Crash", 49, 49)
                        .add("Crash 2", 57, 57)
                        .add("Ride", 51, 51).z));

        p.add(new Preset("Simmons Titan 70",
                "Simmons \"Titan 70 Owner's Manual\", \"MIDI Note Defaults\" p.28 "
                        + "https://simmonsdrums.net/wp-content/uploads/2023/12/Simmons-Titan-70-Manual.pdf. "
                        + "Hi-hat pedal: CC4. EXP pad inputs (77-80) are left unmapped.",
                new B().add("Kick", 36, 36)
                        .add("Snare center", 38, 38)
                        .add("Snare rim", 40, 40)
                        .add("Tom 1", 48, 48)
                        .add("Tom 1 rim", 50, 48)
                        .add("Tom 2", 45, 45)
                        .add("Tom 2 rim", 47, 45)
                        .add("Tom 3", 43, 43)
                        .add("Tom 3 rim", 58, 43)
                        .add("Tom 4", 41, 41)
                        .add("Tom 4 rim", 39, 41)
                        .add("Hi-hat open", 46, 46)
                        .add("Hi-hat closed", 42, 42)
                        .add("Hi-hat pedal", 44, 44)
                        .add("Hi-hat splash (our choice: Open Hi-Hat)", 85, 46)
                        .add("Hi-hat semi-open (Open Hi-Hat, as the manual suggests)", 86, 46)
                        .add("Crash", 49, 49)
                        .add("Crash 2", 57, 57)
                        .add("Ride bow", 51, 51)
                        .add("Ride bell", 53, 53)
                        .add("Ride edge", 59, 51).z));

        p.add(new Preset("EFNOTE 3 / 5 / 7",
                "EFNOTE 3/5/7 User Guide, \"About the MIDI messages\" p.12 "
                        + "(fullcompass.com/common/files/86060-EFNOTE357UserGuide.pdf). "
                        + "Hi-hat pedal: CC4, 0 open to 127 closed.",
                new B().add("Kick", 36, 36)
                        .add("Snare head", 38, 38)
                        .add("Snare rim", 40, 40)
                        .add("Snare side-rim", 37, 37)
                        .add("Tom 1 head", 48, 48)
                        .add("Tom 1 rim", 50, 48)
                        .add("Tom 2 head", 45, 45)
                        .add("Tom 2 rim", 47, 45)
                        .add("Tom 3 head", 43, 43)
                        .add("Tom 3 rim", 58, 43)
                        .add("Tom 4 head", 41, 41)
                        .add("Tom 4 rim", 39, 41)
                        .add("Hi-hat open bow", 46, 46)
                        .add("Hi-hat open edge", 26, 46)
                        .add("Hi-hat closed bow", 42, 42)
                        .add("Hi-hat closed edge", 22, 42)
                        .add("Hi-hat pedal", 44, 44)
                        .add("Crash 1 bow", 49, 49)
                        .add("Crash 1 edge", 55, 49)
                        .add("Crash 1 cup", 54, 49)
                        .add("Crash 2 bow", 57, 57)
                        .add("Crash 2 edge", 52, 57)
                        .add("Crash 2 cup", 56, 57)
                        .add("Crash 3 bow (our choice: Crash Cymbal 2)", 27, 57)
                        .add("Crash 3 edge (our choice: Crash Cymbal 2)", 28, 57)
                        .add("Ride bow", 51, 51)
                        .add("Ride edge", 59, 51)
                        .add("Ride cup", 53, 53).z));

        p.add(new Preset("Yamaha DTX402 / DTX432 / DTX452",
                "Yamaha \"DTX402K DTX432K DTX452K MIDI Reference\", \"MIDI Note Numbers Assigned to Pads\" p.1 "
                        + "(usa.yamaha.com dtx402k_432k_452k_en_rm_a0.pdf)",
                new B().add("Kick", 36, 36)
                        .add("Snare head", 38, 38)
                        .add("Snare open rim shot", 40, 40)
                        .add("Snare closed rim shot", 37, 37)
                        .add("Tom 1", 48, 48)
                        .add("Tom 2", 47, 47)
                        .add("Tom 3", 43, 43)
                        .add("Ride", 51, 51)
                        .add("Crash", 49, 49)
                        .add("Hi-hat open", 46, 46)
                        .add("Hi-hat closed", 42, 42)
                        .add("Hi-hat foot close", 44, 44)
                        .add("Hi-hat splash (our choice: Open Hi-Hat)", 83, 46)
                        .add("Extra pad on KP65 kick", 57, 57).z));

        ALL = Collections.unmodifiableList(p);
        DEFAULT = p.get(1);
    }
}
