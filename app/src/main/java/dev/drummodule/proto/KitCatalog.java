package dev.drummodule.proto;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The kit store's catalogue: free SFZ drum kits the app knows how to download
 * and install. Every URL, size, checksum and licence here was checked against
 * the real download on 2026-12-14 (see docs/kit-store.md for how).
 *
 * Each source packs its kit differently, so each entry carries its own
 * installer recipe: the archive format, whether the archive has one top-level
 * folder to strip, and which .sfz files inside are the playable kits (big kits
 * ship hundreds of helper .sfz files that are not meant to be loaded directly).
 */
final class KitCatalog {
    enum Format { ZIP, TAR_BZ2 }

    /** One playable .sfz inside an installed kit, with a friendly name. */
    static final class Entry {
        final String path, label;

        Entry(String path, String label) {
            this.path = path;
            this.label = label;
        }
    }

    static final class Kit {
        final String id, name, source, author, licence, licenceUrl, homepage, desc;
        final String url;
        final Format format;
        /** Archive has a single top-level folder whose contents become the kit folder. */
        final boolean stripTopFolder;
        /** Exact download size in bytes, or 0 when the server doesn't say (GitHub snapshots). */
        final long downloadBytes;
        /** Approximate unpacked size in bytes, for the free-space check. */
        final long installBytes;
        /** SHA-256 of the archive, or null when the archive is generated on the fly. */
        final String sha256;
        final List<Entry> entries;
        final String recipe;
        /**
         * Files to copy after unpacking, as {from, to} pairs relative to the kit
         * folder. Karoryfer ships its e-kit programs in Programs/ekit/, but their
         * #include paths only resolve from Programs/, so they are copied up.
         */
        String[][] copies = new String[0][];

        Kit withCopies(String[][] c) {
            copies = c;
            return this;
        }

        /**
         * Text edits after unpacking, as {file, find, replace}. Each find must
         * occur exactly once or the install fails. Used to move toms onto the
         * notes the app's pad presets send (48, 45, 43).
         */
        String[][] edits = new String[0][];

        Kit withEdits(String[][] e) {
            edits = e;
            return this;
        }

        /**
         * Kit note to play for each of the app's internal pad notes, as pairs
         * {appNote, kitNote}. Every MIDI preset (ATV, Roland, Alesis, ...) turns
         * its module's notes into the same internal layout (kick 36, snare 38,
         * rim 40, cross-stick 37, toms 48/45/43/41, hi-hat 42/46/44, crash
         * 49/57, ride 51, bell 53), so one map per kit fixes it for every module.
         * Notes not listed play as they are.
         */
        int[][] notes = new int[0][];

        Kit withNotes(int[][] n) {
            notes = n;
            return this;
        }

        /**
         * Kit note for a half-open hi-hat, or -1. For kits whose hi-hat has
         * separate tight / loose / open keys and no CC4 openness (SM Drums), so
         * the pedal can step through three sounds instead of two.
         */
        int halfOpenHat = -1;

        Kit withHalfOpenHat(int kitNote) {
            halfOpenHat = kitNote;
            return this;
        }

        /**
         * Kit key, added by the recipe, that crossfades the kit's hi-hat
         * openings by CC4 (127 = closed), or -1. When set, the app's hi-hat
         * splits play this key at every pedal position instead of switching
         * between separate open and closed keys.
         */
        int xfadeHat = -1;

        Kit withXfadeHat(int kitKey) {
            xfadeHat = kitKey;
            return this;
        }

        /**
         * How many hi-hat openings the kit recorded for a stick hit on the bow
         * (tight or closed through to open), and what they are, from an audit of
         * its sample names in sfizz (docs/kit-store.md, 2026-12-19). 0 = not
         * audited. Shown on the store card and the installed kit's row.
         */
        int hatOpenings;
        String hatDetail = "";

        Kit withHatOpenings(int n, String detail) {
            hatOpenings = n;
            hatDetail = detail;
            return this;
        }

        /** "Hi-hat: 6 openings (tight, closed, ...)" or "" when not audited. */
        String hatLabel() {
            if (hatOpenings <= 0) return "";
            return "Hi-hat: " + hatOpenings + (hatOpenings == 1 ? " opening" : " openings")
                    + (hatDetail.isEmpty() ? "" : " (" + hatDetail + ")");
        }

        /** The full map, index = app note, value = kit note. */
        int[] noteMap() {
            int[] m = new int[128];
            for (int i = 0; i < 128; i++) m[i] = i;
            for (int[] p : notes) m[p[0]] = p[1];
            return m;
        }

        Kit(String id, String name, String source, String author, String licence, String licenceUrl,
                String homepage, String desc, String url, Format format, boolean stripTopFolder,
                long downloadBytes, long installBytes, String sha256, String recipe, Entry... entries) {
            this.id = id;
            this.name = name;
            this.source = source;
            this.author = author;
            this.licence = licence;
            this.licenceUrl = licenceUrl;
            this.homepage = homepage;
            this.desc = desc;
            this.url = url;
            this.format = format;
            this.stripTopFolder = stripTopFolder;
            this.downloadBytes = downloadBytes;
            this.installBytes = installBytes;
            this.sha256 = sha256;
            this.recipe = recipe;
            this.entries = Collections.unmodifiableList(Arrays.asList(entries));
        }

        /** Folder name under the kits directory. */
        String folder() {
            return "store-" + id;
        }

        /** Size to show on the button: the download when known, else the unpacked estimate. */
        long displayBytes() {
            return downloadBytes > 0 ? downloadBytes : installBytes;
        }
    }

    private static final long MB = 1024L * 1024L;

    private static final String CC_BY_SA_3 = "https://creativecommons.org/licenses/by-sa/3.0/";
    private static final String CC_BY_4 = "https://creativecommons.org/licenses/by/4.0/";
    private static final String CC_BY_SA_4 = "https://creativecommons.org/licenses/by-sa/4.0/";
    private static final String CC0 = "https://creativecommons.org/publicdomain/zero/1.0/";

    private static final String AVL_HOME = "https://www.bandshed.net/avldrumkits/";
    private static final String AVL_DIR = "https://www.bandshed.net/sounds/AVLDrumkits_SFZ/";
    private static final String AVL_RECIPE = "Download the kit's .zip from bandshed.net, check its SHA-256, unpack, load the bundled .sfz.";

    private static final String KARO_RECIPE = "Download the release .zip from GitHub (sfzinstruments), check its SHA-256, unpack, copy the e-kit programs from Programs/ekit/ up into Programs/ (their includes only resolve from there), list the kit programs. The e-kit versions read hi-hat openness from CC4.";

    /**
     * SM Drums e-kit hi-hat: its tight (42), loose (44) and open (46) hats again
     * on one key, crossfaded by CC4 (open below 24, open to loose 24-64, loose to
     * tight 64-112, tight from 112; the engine rescales CC4 so CLOSED FROM is
     * 112). Each mapping file is included a second time, as a copy (sfizz skips
     * a path it has already included), after redefining its key. The three
     * layers share the hat choke group, and one key doesn't choke itself, so a
     * hit doesn't cut its own crossfade partner.
     */
    static final int SM_XF_KEY = 66;
    private static final String[][] SM_XF_COPIES = {
            { "Programs/mappings/smdrums_sfz_closedhat.sfz", "Programs/mappings/ekit_xf_closedhat.sfz" },
            { "Programs/mappings/smdrums_sfz_loosehat.sfz", "Programs/mappings/ekit_xf_loosehat.sfz" },
            { "Programs/mappings/smdrums_sfz_openhat.sfz", "Programs/mappings/ekit_xf_openhat.sfz" } };
    private static final String SM_CURVES = "#include \"mappings/smdrums_curves.sfz\"";
    private static final String[][] SM_XF_EDITS = { { "Programs/SM_Drums_kit.sfz", SM_CURVES, SM_CURVES + "\n\n"
            + "// e-kit (drum module app): tight, loose and open hats crossfaded by the\n"
            + "// hi-hat pedal (CC4, 127 = closed) on one key.\n"
            + "#define $HHCLOSEKEY " + SM_XF_KEY + "\n"
            + "#define $HHLOOSEKEY " + SM_XF_KEY + "\n"
            + "#define $HHOPENKEY " + SM_XF_KEY + "\n"
            + "<master> xfin_locc4=64 xfin_hicc4=112\n"
            + "#include \"mappings/ekit_xf_closedhat.sfz\"\n"
            + "<master> xfin_locc4=24 xfin_hicc4=64 xfout_locc4=64 xfout_hicc4=112\n"
            + "#include \"mappings/ekit_xf_loosehat.sfz\"\n"
            + "<master> xfout_locc4=24 xfout_hicc4=64\n"
            + "#include \"mappings/ekit_xf_openhat.sfz\"\n" } };

    private static final String SNAPSHOT_RECIPE = "Download a snapshot .zip of the GitHub repo at a pinned commit (generated by GitHub, so no checksum or size up front), strip the top folder, use the stereo .sfz files.";

    /**
     * AVL kits have two toms: 45 (with its edge on 47) and the floor tom 41
     * (edge on 43). Their 48 is a hi-hat swish, so tom 1 must not reach it.
     */
    private static final int[][] AVL_NOTES = { { 48, 45 }, { 50, 45 }, { 43, 41 } };

    /**
     * Swirly's hi-hat ships for keyboards (CC4 127 = open). Its keymap has a
     * commented e-kit block (127 = closed, like every module preset here); these
     * edits switch to those values. Each find starts at a line break so it can't
     * match the commented copy.
     */
    private static final String SWIRLY_HAT_KEYMAP = "Programs/keymaps/keymap_hi_hat.sfz";
    private static final String[][] SWIRLY_EKIT_HATS = {
        { SWIRLY_HAT_KEYMAP, "\n#define $HTCLOSELO 0", "\n#define $HTCLOSELO 103" },
        { SWIRLY_HAT_KEYMAP, "\n#define $HTLOOSELO 27", "\n#define $HTLOOSELO 78" },
        { SWIRLY_HAT_KEYMAP, "\n#define $HTHALFLO 78", "\n#define $HTHALFLO 27" },
        { SWIRLY_HAT_KEYMAP, "\n#define $HTOPENLO 103", "\n#define $HTOPENLO 0" },
        { SWIRLY_HAT_KEYMAP, "\n#define $HTCLOSEHI 26", "\n#define $HTCLOSEHI 127" },
        { SWIRLY_HAT_KEYMAP, "\n#define $HTLOOSEHI 51", "\n#define $HTLOOSEHI 102" },
        { SWIRLY_HAT_KEYMAP, "\n#define $HTHALFHI 102", "\n#define $HTHALFHI 51" },
        { SWIRLY_HAT_KEYMAP, "\n#define $HTOPENHI 127", "\n#define $HTOPENHI 26" },
    };

    /**
     * Virtuosity Drums: the store program is a copy of 02-full-kit.sfz that uses
     * the kit's own e-drum hi-hat keymap (keymaps/hihat_on_pedal: closed on 42,
     * half / 3-4 / open on 46 by CC4) and leaves out the mid, room, vintage and
     * "epic" mics. Those are switched off by default anyway (their volume CCs start
     * at 0), but sfizz would still preload them: 517 MB of RAM instead of 196 MB.
     */
    private static final String VD_PROGRAM = "Programs/02-full-kit-ekit.sfz";
    private static final String VD_HAT_KEYMAP = "Programs/keymaps/hihat_on_pedal/keymap.sfz";
    private static final String[] VD_UNUSED_MICS = { "oh_epic_all", "oh_epic_perc", "mid_all", "mid_perc",
        "mid_epic_all", "mid_epic_perc", "room_all", "room_perc", "room_epic_all", "room_epic_perc",
        "lofi_all", "lofi_epic_all" };

    private static String[][] virtuosityEdits() {
        java.util.List<String[]> e = new java.util.ArrayList<>();
        e.add(new String[] { VD_PROGRAM, "#include \"keymaps/keymap.sfz\"",
            "#include \"keymaps/hihat_on_pedal/keymap.sfz\"" });
        for (String m : VD_UNUSED_MICS)
            e.add(new String[] { VD_PROGRAM, "\n#include \"mappings/" + m + ".sfz\"", "\n" });
        // The pedal keymap is for keyboards (CC4 127 = open). Flip it to the e-kit
        // direction (127 = closed): open 0-42, 3/4 43-84, half 85-127.
        e.add(new String[] { VD_HAT_KEYMAP, "\n#define $HH_HALF_LOCC 0", "\n#define $HH_HALF_LOCC 85" });
        e.add(new String[] { VD_HAT_KEYMAP, "\n#define $HH_HALF_HICC 42", "\n#define $HH_HALF_HICC 127" });
        e.add(new String[] { VD_HAT_KEYMAP, "\n#define $HH_OPEN_LOCC 85", "\n#define $HH_OPEN_LOCC 0" });
        e.add(new String[] { VD_HAT_KEYMAP, "\n#define $HH_OPEN_HICC 127", "\n#define $HH_OPEN_HICC 42" });
        // The hi-hat "silence" regions (which choke ringing hats) sit under
        // note_polyphony=0. ARIA reads 0 as unlimited; sfizz clamps it to 1, so a
        // silence region kills the closed hat started by the same hit and 42 is
        // mute. Give the silences their own room. These files use CRLF.
        for (String mic : new String[] { "kickmic", "snaremic", "oh" })
            e.add(new String[] { "Programs/mappings/" + mic + "_all.sfz",
                "note_polyphony=0\r\n#include \"mappings/" + mic + "/hh_silences_map.sfz\"",
                "note_polyphony=16\r\n#include \"mappings/" + mic + "/hh_silences_map.sfz\"" });
        return e.toArray(new String[0][]);
    }

    /** Pinned commits, so a later change upstream can't break the paths below. */
    private static final String MULDJORD_COMMIT = "fc165714974aa843125ce88597f341b31376e1d5";
    private static final String NAKED_COMMIT = "407732a548606ac715ad8f3fbac63d9f4df77c0d";
    private static final String SONOR_COMMIT = "ef3e32058924ed1c3335e86d03094d3f310a9104";
    private static final String SM_COMMIT = "32cfbff5df7f33226dfd64d021a58beed8c71ba6";

    private static String snapshot(String repo, String commit) {
        return "https://codeload.github.com/sfzinstruments/" + repo + "/zip/" + commit;
    }

    static final List<Kit> KITS = Collections.unmodifiableList(Arrays.asList(
        // ---- AVL Drumkits (Glen MacArthur, bandshed.net): one small zip per kit.
        new Kit("avl-black-pearl", "AVL Black Pearl", "AVL Drumkits", "Glen MacArthur", "CC BY-SA 3.0", CC_BY_SA_3,
                AVL_HOME, "Pearl 22\" kick, 14\" snare, 12\" and 16\" toms, Sabian cymbals. 5 velocity layers.",
                AVL_DIR + "BLACK_PEARL_2023_repack.zip", Format.ZIP, true,
                14176289L, 21 * MB, "1ab43270ce4ea5d8794e98b158210a566e431d7e76646ef778ebabafba807609", AVL_RECIPE,
                new Entry("Black_Pearl_2023_repack.sfz", "AVL Black Pearl")).withNotes(AVL_NOTES).withHatOpenings(2, "closed, semi-open"),
        new Kit("avl-red-zeppelin", "AVL Red Zeppelin", "AVL Drumkits", "Glen MacArthur", "CC BY-SA 3.0", CC_BY_SA_3,
                AVL_HOME, "Ludwig 26\" kick, 14\" snare and toms, Zildjian cymbals. 5 velocity layers.",
                AVL_DIR + "RED_ZEPPELIN_2023_repack.zip", Format.ZIP, true,
                17853157L, 28 * MB, "9f5c5e5a76decae7eb63b2242f91a51210e91f7e5bb57587352c544721b1012f", AVL_RECIPE,
                new Entry("Red_Zeppelin_2023_repack.sfz", "AVL Red Zeppelin")).withNotes(AVL_NOTES).withHatOpenings(2, "closed, semi-open"),
        new Kit("avl-blonde-bop", "AVL Blonde Bop", "AVL Drumkits", "Glen MacArthur", "CC BY-SA 3.0", CC_BY_SA_3,
                AVL_HOME, "TAMA 18\" kick, 13\" snare, 10\" and 14\" toms. Played with sticks.",
                AVL_DIR + "BLONDE_BOP_SFZ.zip", Format.ZIP, true,
                18894879L, 30 * MB, "a89629acd89a888e628bc790e1d3406bb03f6b9ad9b7f634298b23d79c8c5d2d", AVL_RECIPE,
                new Entry("BLONDE_BOP.sfz", "AVL Blonde Bop")).withNotes(AVL_NOTES).withHatOpenings(2, "closed, semi-open"),
        new Kit("avl-blonde-bop-hr", "AVL Blonde Bop HR", "AVL Drumkits", "Glen MacArthur", "CC BY-SA 3.0", CC_BY_SA_3,
                AVL_HOME, "The Blonde Bop kit played with Hot Rods instead of sticks.",
                AVL_DIR + "BLONDE_BOP_HR_SFZ.zip", Format.ZIP, true,
                16892964L, 30 * MB, "761c2b7492d2793662d76b6f2b89a72ac48fb547d6e5d4d0561bbdea28aa1468", AVL_RECIPE,
                new Entry("BLONDE_BOP_HR.sfz", "AVL Blonde Bop HR")).withNotes(AVL_NOTES).withHatOpenings(2, "closed, semi-open"),

        // ---- Salamander Drumkit (Alexander Holm), Internet Archive copy.
        new Kit("salamander", "Salamander Drumkit", "Internet Archive", "Alexander Holm", "CC BY-SA 3.0", CC_BY_SA_3,
                "https://archive.org/details/SalamanderDrumkit",
                "18\" kick, two 14\" snares, 12\" and 14\" toms, Paiste and Stagg cymbals. Up to 20 samples per velocity.",
                "https://archive.org/download/SalamanderDrumkit/salamanderDrumkit.tar.bz2", Format.TAR_BZ2, false,
                387611727L, 479 * MB, "34e746ec1721bb530b1caf5b17443ae3cde45a2cce1a80e2637e4c11d6f1e3f5",
                "Download the .tar.bz2 from archive.org, check its SHA-256, unpack (bzip2 + tar), load ALL.sfz. The per-instrument .sfz files are listed too.",
                new Entry("ALL.sfz", "Salamander Drumkit")).withNotes(new int[][] {
                    { 37, 41 }, { 41, 43 }, { 47, 45 }, { 48, 45 }, { 50, 45 }, { 49, 55 }, { 51, 52 } })
                .withHatOpenings(9, "closed, 7 semi-open, open; the pedal can't reach the semi-opens yet"),

        // ---- Karoryfer Samples (CC0), GitHub release zips via sfzinstruments.
        new Kit("big-rusty", "Big Rusty Drums", "Karoryfer Samples", "Karoryfer Samples", "CC0 1.0", CC0,
                "https://karoryfer-samples.myshopify.com/pages/free-big-rusty-drums",
                "Handmade Polish drums: 24\" kick, 14\" wooden snare, four toms, Sabian cymbals. Sticks, brushes and mallets.",
                "https://github.com/sfzinstruments/karoryfer.big-rusty-drums/releases/download/v1.100/Big_Rusty_Drums_1100.zip",
                Format.ZIP, false, 619600370L, 697 * MB,
                "d4a9990acd19376d91ce446dae415c81428728b5adebb6a88eddbb3a6aac8744", KARO_RECIPE,
                new Entry("Programs/01-full-ekit.sfz", "Big Rusty Drums")).withNotes(new int[][] {
                    { 48, 47 }, { 50, 47 }, { 47, 45 } }).withCopies(new String[][] {
                    { "Programs/ekit/01-full.sfz", "Programs/01-full-ekit.sfz" } })
                .withHatOpenings(6, "tight, closed, loose, quarter, half, open"),
        new Kit("swirly", "Swirly Drums", "Karoryfer Samples", "Karoryfer Samples", "CC0 1.0", CC0,
                "https://karoryfer-samples.myshopify.com/pages/free-swirly-drums",
                "Played with brushes: 20\" marching kick, five toms, six cymbals, plus cajon, djembe, bongos and darbouka.",
                "https://github.com/sfzinstruments/karoryfer.swirly-drums/releases/download/v1.104/Swirly.Drums_1104.zip",
                Format.ZIP, false, 868594745L, 1742 * MB,
                "dbeb1ad04052da1bada490ced8cc7d9fdd3b21ea90f7c6020269968b70f836c3",
                "Download the release .zip from GitHub (sfzinstruments), check its SHA-256, unpack, switch the hi-hat to e-kit pedal values, list Programs/Full_kit.sfz.",
                new Entry("Programs/Full_kit.sfz", "Swirly Drums")).withNotes(new int[][] {
                    { 37, 40 }, { 53, 51 } }).withEdits(SWIRLY_EKIT_HATS)
                .withHatOpenings(6, "tight, closed, sizzling, quarter, half, open"),
        new Kit("unruly", "Unruly Drums", "Karoryfer Samples", "Karoryfer Samples", "CC0 1.0", CC0,
                "https://karoryfer-samples.myshopify.com/pages/free-unruly-drums",
                "Every drum is a snare: 20\" marching kick with snare wires, 14\" snare, 13\" and 22\" snares as toms. "
                        + "Sticks and brushes.",
                "https://github.com/sfzinstruments/karoryfer.unruly-drums/releases/download/v1.100/Unruly_Drums_1100.zip",
                Format.ZIP, false, 676343466L, 777 * MB,
                "8d8d8075570088658cfce5de6cc6df1fa1340cac9ec808da130e19b1463b1f90", KARO_RECIPE,
                new Entry("Programs/01-kit-sticks-ekit.sfz", "Unruly Drums"),
                new Entry("Programs/02-kit-brushes-ekit.sfz", "Unruly Drums (brushes)")).withNotes(new int[][] {
                    { 48, 47 }, { 50, 47 }, { 47, 45 }, { 43, 41 } }).withCopies(new String[][] {
                    { "Programs/ekit/01-kit-sticks.sfz", "Programs/01-kit-sticks-ekit.sfz" },
                    { "Programs/ekit/02-kit-brushes.sfz", "Programs/02-kit-brushes-ekit.sfz" } })
                .withHatOpenings(6, "tight, closed, loose, quarter, half, open"),

        // ---- SFZ conversions kept as plain GitHub repos (no release files).
        new Kit("muldjord", "DrumGizmo MuldjordKit", "sfzinstruments (GitHub)", "Lars Muldjord / DrumGizmo team, SFZ by kinwie",
                "CC BY 4.0", CC_BY_4, "https://sfzinstruments.github.io/drums/muldjord_kit",
                "Tama Superstar metal/rock kit: 2 kicks, 4 toms, china.",
                snapshot("DrumGizmo.MuldjordKit", MULDJORD_COMMIT), Format.ZIP, true, 0, 340 * MB, null, SNAPSHOT_RECIPE,
                new Entry("DrumGizmo/MuldjordKit/Stereo/DrumGizmo MuldjordKit.sfz", "DrumGizmo MuldjordKit")).withNotes(new int[][] {
                    { 45, 47 }, { 43, 45 }, { 40, 37 } }).withHatOpenings(2, "closed, open"),
        new Kit("naked", "Naked Drums", "sfzinstruments (GitHub)", "Wilkinson Audio, SFZ by kinwie",
                "CC BY 4.0", CC_BY_4, "https://sfzinstruments.github.io/drums/naked_drums",
                "Yamaha Recording Custom, 10 round robins, up to 5 velocity layers.",
                snapshot("WilkinsonAudio.NakedDrums", NAKED_COMMIT), Format.ZIP, true, 0, 1235 * MB, null, SNAPSHOT_RECIPE,
                new Entry("Wilkinson Audio/Naked Drums/User/Naked Drums GM.sfz", "Naked Drums"))
                .withHatOpenings(4, "tight, closed, half, open"),
        new Kit("sams-sonor", "Sam's Sonor", "sfzinstruments (GitHub)", "Sam Greene, SFZ by kinwie",
                "CC BY-SA 4.0", CC_BY_SA_4, "https://sfzinstruments.github.io/drums/sams_sonor",
                "Sonor Force 3001, at least 4 velocity layers per sound.",
                snapshot("SamsSonor", SONOR_COMMIT), Format.ZIP, true, 0, 36 * MB, null, SNAPSHOT_RECIPE,
                new Entry("SamsSonor.sfz", "Sam's Sonor")).withNotes(new int[][] {
                    { 48, 45 }, { 50, 45 }, { 47, 45 }, { 41, 43 }, { 57, 52 } })
                .withHatOpenings(3, "closed, half, open"),
        // SM Drums: the authors' Sforzando version (SFZ by D. Smolken), mirrored on
        // GitHub by sfzinstruments. The authors' site says it is free; it names no
        // licence. Hi-hat has separate keys (no CC4): the app's open/closed split
        // picks 42 or 46. Its keymap: toms 48/47/45/43, foot hat 50, crashes 54-57,
        // rides 60-63.
        new Kit("sm-drums", "SM Drums", "SM Drums (GitHub mirror)",
                "Scott McLean, Tod Stillwell, Suleiman Ali; SFZ by D. Smolken",
                "Free (authors' terms)", "https://smmdrums.wordpress.com/about/",
                "https://smmdrums.wordpress.com/for-sfz-sforzando/",
                "Up to 49 velocity layers: 4 toms, 4 crashes, china, 2 rides.",
                "https://codeload.github.com/sfzinstruments/SMDrums/zip/" + SM_COMMIT, Format.ZIP, true, 0, 3500 * MB, null,
                SNAPSHOT_RECIPE, new Entry("Programs/SM_Drums_kit.sfz", "SM Drums")).withNotes(new int[][] {
                    { 40, 39 }, { 45, 47 }, { 43, 45 }, { 41, 43 }, { 50, 48 }, { 44, 50 },
                    { 49, 56 }, { 51, 62 }, { 53, 63 } }).withHalfOpenHat(44)
                    .withCopies(SM_XF_COPIES).withEdits(SM_XF_EDITS).withXfadeHat(SM_XF_KEY)
                    .withHatOpenings(3, "tight, loose, open"),

        // ---- Versilian Studios and Karoryfer (CC0), GitHub release zip.
        new Kit("virtuosity", "Virtuosity Drums", "Versilian Studios", "Versilian Studios and Karoryfer Samples",
                "CC0 1.0", CC0, "https://versilian-studios.com/virtuosity-drums/",
                "Jazz kit: 2 toms, 3 mics, up to 36 velocity layers, half-open hi-hat.",
                "https://github.com/sfzinstruments/virtuosity_drums/releases/download/v0.925/Virtuosity_Drums_v0.925.zip",
                Format.ZIP, false, 1227151376L, 1420 * MB,
                "c6c5d0fe11a394e94be3146a950c3377ec102cb57d189d5a23cec26183d1963a",
                "Download the release .zip from GitHub (sfzinstruments), check its SHA-256, unpack, make an e-kit copy of the full kit (pedal hi-hat keymap, CC4 flipped to 127 = closed, unused mics left out), list it.",
                new Entry(VD_PROGRAM, "Virtuosity Drums")).withCopies(new String[][] {
                    { "Programs/02-full-kit.sfz", VD_PROGRAM } }).withEdits(virtuosityEdits()).withNotes(new int[][] {
                    { 45, 48 }, { 43, 41 }, { 47, 50 }, { 37, 88 } })
                    .withHatOpenings(4, "closed, half, three-quarter, open")
    ));

    static Kit byId(String id) {
        for (Kit k : KITS) if (k.id.equals(id)) return k;
        return null;
    }

    private KitCatalog() {}
}
