package dev.drummodule.proto;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The reverb "spaces" store: free impulse-response packs the FX tab can
 * download and use for the convolution reverb. Same installer as the kit store
 * (KitInstaller: resumable download, SHA-256 check, unzip, manifest), but into
 * its own folder so IRs never show up as kits.
 *
 * Every URL, size, checksum and licence here was checked against the real
 * download on 2026-12-14. The app downloads from each author's own server, so
 * it never redistributes the files itself. RT60 values in the labels were
 * measured from the files (Schroeder integration, T20 extrapolated).
 *
 * Left out for now: OpenAIR (CC BY per IR, but its server's TLS certificate
 * had expired on 2026-12-14, so Android would refuse the download), EchoThief
 * and Samplicity M7 (terms unclear for redistribution in an app).
 */
final class IrCatalog {
    private static final long MB = 1024L * 1024L;

    /** One IR inside a pack. */
    static final class Ir {
        final KitCatalog.Kit pack;
        final KitCatalog.Entry entry;

        Ir(KitCatalog.Kit pack, KitCatalog.Entry entry) {
            this.pack = pack;
            this.entry = entry;
        }

        /** Saved in the FX settings: "packId/path inside the pack". */
        String id() {
            return pack.id + "/" + entry.path;
        }
    }

    private static final String SP_TOP = "Sonic Palimpsest -Impulse Response Library/";
    private static final String SP_COVERED = SP_TOP + "03 Number 3 Covered Slip/";
    private static final String SP_HOUSE = SP_TOP + "06_Commissioners_House/DPA4061-Stereo-48K-BURST/";
    private static final String SP_SHELTER = SP_TOP + "07_Air_Raid_Shelter/07-DPA 4061-Stereo-48K-BURST/";

    static final KitCatalog.Kit SONIC_PALIMPSEST = new KitCatalog.Kit(
            "ir-sonic-palimpsest",
            "Chatham Historic Dockyard",
            "Sonic Palimpsest (University of Kent)",
            "Sonic Palimpsest project",
            "CC BY 4.0",
            "https://creativecommons.org/licenses/by/4.0/",
            "https://research.kent.ac.uk/sonic-palimpsest/impulse-responses/",
            "Real spaces recorded at Chatham Historic Dockyard: the rope-making Ropery, a tarred-yarn store, "
                    + "a huge covered slipway, a destroyer, a submarine, a Georgian house and an air-raid shelter.",
            "https://drive.usercontent.google.com/download?id=1utDu8wCdpj6fj0AlXNMXMIeWgn93arEF&export=download&confirm=t",
            KitCatalog.Format.ZIP, false, 31030065L, 43L * MB,
            "8424f9992bb4fa15cc85b16fc7e5398aad2192822edd21740fbb1e51da7927fe",
            "Download the library .zip the project links from its page (Google Drive), check its SHA-256, unpack, "
                    + "use the stereo recordings.",
            new KitCatalog.Entry(SP_TOP + "01 Ropery/01-Ropery-ST450-Stereo-BURST.wav", "Ropery · 0.9 s"),
            new KitCatalog.Entry(SP_TOP + "02 Tarred Yarn Store/02a-TYS-ST450-Stereo-BURST.wav", "Tarred Yarn Store A · 1.2 s"),
            new KitCatalog.Entry(SP_TOP + "02 Tarred Yarn Store/02b-TYS-ST450-Stereo-BURST.wav", "Tarred Yarn Store B · 1.2 s"),
            new KitCatalog.Entry(SP_COVERED + "03a-#3Mezz-ST540—Stereo-BURST.wav", "No. 3 Covered Slip, mezzanine · 3.3 s"),
            new KitCatalog.Entry(SP_COVERED + "03b-#3Ground-ST450—Stereo-BURST.wav", "No. 3 Covered Slip, ground · 4.6 s"),
            new KitCatalog.Entry(SP_TOP + "04_Cavalier/04a-Cavalier_RearMess01-DPA4061-BURST.wav", "HMS Cavalier, rear mess · 0.6 s"),
            new KitCatalog.Entry(SP_TOP + "04_Cavalier/04b-Cavalier_FrontMess01-DPA4061-BURST.wav", "HMS Cavalier, front mess · 0.5 s"),
            new KitCatalog.Entry(SP_TOP + "05_Ocelot/05a_Ocelot_Front-DPA4061-Stereo-48K-BURST.wav", "HMS Ocelot submarine, front · 0.9 s"),
            new KitCatalog.Entry(SP_TOP + "05_Ocelot/05b_Ocelot_Rear-DPA4061-Stereo-48K-BURST.wav", "HMS Ocelot submarine, rear · 0.9 s"),
            new KitCatalog.Entry(SP_HOUSE + "06a_CHouse-Cellar_DPA4061-Stereo-48K-BURST.wav", "Commissioner's House, cellar · 0.4 s"),
            new KitCatalog.Entry(SP_HOUSE + "06b_CHouse-GF_BilliardRoom_DPA4061-Stereo-48K-BURST.wav", "Commissioner's House, billiard room · 0.8 s"),
            new KitCatalog.Entry(SP_HOUSE + "06c_CHouse-1stFl_DrawingRoom_DPA4061-Stereo-48K-BURST.wav", "Commissioner's House, drawing room · 0.7 s"),
            new KitCatalog.Entry(SP_HOUSE + "06d_CHouse-2ndFl_Landing_DPA4061-Stereo-48K-BURST.wav", "Commissioner's House, landing · 0.8 s"),
            new KitCatalog.Entry(SP_HOUSE + "06e_CHouse-2ndFl_LargeBedRoom_DPA4061-Stereo-48K-BURST.wav", "Commissioner's House, large bedroom · 1.0 s"),
            new KitCatalog.Entry(SP_SHELTER + "07a-AirRaidShelterCentre-DPA 4061-Stereo-48K-BURST.wav", "Air-raid shelter, centre · 2.1 s"),
            new KitCatalog.Entry(SP_SHELTER + "07c-AirRaidShelterFront-DPA 4061-Stereo-48K-BURST.wav", "Air-raid shelter, front · 1.8 s"),
            new KitCatalog.Entry(SP_SHELTER + "07b-AirRaidShelterRear-DPA 4061-Stereo-48K-BURST.wav", "Air-raid shelter, rear · 1.2 s"));

    static final KitCatalog.Kit VOXENGO = new KitCatalog.Kit(
            "ir-voxengo",
            "Voxengo modelled spaces",
            "Voxengo",
            "Aleksey Vaneev",
            "Free, any use (not for resale)",
            "https://www.voxengo.com/impulses/",
            "https://www.voxengo.com/impulses/",
            "Computer-modelled rooms and halls (made with Voxengo Impulse Modeler, not recordings). "
                    + "Includes two drum rooms.",
            "https://www.voxengo.com/files/impulses/IMreverbs.zip",
            KitCatalog.Format.ZIP, false, 7070884L, 14L * MB,
            "712e6baeca7a0ed04934d84a1a2cdbb6501c63bd851c33588ad0d3de22390588",
            "Download IMreverbs.zip from voxengo.com, check its SHA-256, unpack (license.txt is kept with the files).",
            new KitCatalog.Entry("Small Drum Room.wav", "Small Drum Room · 0.5 s"),
            new KitCatalog.Entry("Nice Drum Room.wav", "Nice Drum Room · 0.6 s"),
            new KitCatalog.Entry("Highly Damped Large Room.wav", "Highly Damped Large Room · 0.5 s"),
            new KitCatalog.Entry("Trig Room.wav", "Trig Room · 0.6 s"),
            new KitCatalog.Entry("Masonic Lodge.wav", "Masonic Lodge · 0.5 s"),
            new KitCatalog.Entry("French 18th Century Salon.wav", "French 18th Century Salon · 0.6 s"),
            new KitCatalog.Entry("Ruby Room.wav", "Ruby Room · 0.9 s"),
            new KitCatalog.Entry("Scala Milan Opera Hall.wav", "Scala Milan Opera Hall · 1.0 s"),
            new KitCatalog.Entry("Five Columns.wav", "Five Columns · 1.0 s"),
            new KitCatalog.Entry("Rays.wav", "Rays · 1.1 s"),
            new KitCatalog.Entry("Musikvereinsaal.wav", "Musikvereinsaal · 1.5 s"),
            new KitCatalog.Entry("In The Silo.wav", "In The Silo · 1.7 s"),
            new KitCatalog.Entry("Vocal Duo.wav", "Vocal Duo · 2.2 s"),
            new KitCatalog.Entry("Parking Garage.wav", "Parking Garage · 2.4 s"),
            new KitCatalog.Entry("St Nicolaes Church.wav", "St Nicolaes Church · 3.4 s"),
            new KitCatalog.Entry("Large Wide Echo Hall.wav", "Large Wide Echo Hall · 4.6 s"));

    static final List<KitCatalog.Kit> PACKS = Collections.unmodifiableList(Arrays.asList(SONIC_PALIMPSEST, VOXENGO));

    private IrCatalog() {}

    /** Where IR packs are installed; set by MainActivity at start-up (null until then or if storage is missing). */
    static File dir;

    static KitCatalog.Kit packById(String id) {
        for (KitCatalog.Kit k : PACKS) if (k.id.equals(id)) return k;
        return null;
    }

    /** The IR an FX setting names, or null if it isn't in the catalogue. */
    static Ir byId(String id) {
        if (id == null) return null;
        int slash = id.indexOf('/');
        if (slash < 0) return null;
        KitCatalog.Kit p = packById(id.substring(0, slash));
        if (p == null) return null;
        String path = id.substring(slash + 1);
        for (KitCatalog.Entry e : p.entries) if (e.path.equals(path)) return new Ir(p, e);
        return null;
    }

    /** The .wav of an IR, or null when its pack isn't installed. */
    static File fileOf(Ir ir) {
        if (ir == null || dir == null || !KitInstaller.isInstalled(dir, ir.pack)) return null;
        File f = new File(KitInstaller.installDir(dir, ir.pack), ir.entry.path);
        return f.isFile() ? f : null;
    }

    /** Every IR whose pack is installed, in catalogue order. */
    static List<Ir> installed() {
        List<Ir> out = new ArrayList<>();
        if (dir == null) return out;
        for (KitCatalog.Kit p : PACKS) {
            if (!KitInstaller.isInstalled(dir, p)) continue;
            for (KitCatalog.Entry e : p.entries) out.add(new Ir(p, e));
        }
        return out;
    }
}
