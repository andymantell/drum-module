package dev.drummodule.proto;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Readable names for the sounds of each store kit, by the kit's own MIDI note
 * (what the pad labels and the long-press sound list show). Kits not listed,
 * and notes not listed, fall back to a cleaned-up sample file name.
 *
 * Sources, checked 2026-12-14. Brands, models and sizes appear only where a
 * source states them:
 * - AVL kits: the sample file names in each kit's .sfz (e.g.
 *   "49-SabianAA-16-Crash"), from bandshed.net.
 * - Big Rusty, Swirly, Unruly: Karoryfer's product pages (shop.karoryfer.com)
 *   and the keymaps in the kits' Programs/keymap(s) folders.
 * - Naked Drums: sfzinstruments.github.io/drums/naked_drums (Yamaha Recording
 *   Custom, 22" kick, 10/12/13/14/16" toms; cymbals are a Sabian and Zildjian
 *   mix with no per-piece brand) and its GM keymap. Toms 1 to 5 are taken as
 *   10" to 16" in order.
 * - MuldjordKit: the repo README (Tama Superstar; no cymbal brands) and
 *   Data/keymap.txt (rl/rr = ride left/right, cl/cr = crash left/right).
 * - Sam's Sonor: the repo README (Sonor Force 3001) and its sample names.
 * - SM Drums: the keymap and sample names (sizes only; the site names no brands).
 * - Virtuosity Drums: Programs/keymaps (the site names no brands or sizes).
 * - Salamander: sample names in ALL.sfz (archive.org gives no kit details).
 * Mechanical noises and rim clicks whose keymap names are unclear are left out.
 */
final class KitSoundNames {
    private static final Map<String, String[]> BY_KIT = new HashMap<>();

    private static void kit(String id, String... entries) {
        BY_KIT.put(id, entries);
    }

    static {
        kit("avl-black-pearl",
                "35=Stick click", "36=22\" Pearl kick", "37=14\" Pearl snare cross-stick", "38=14\" Pearl snare",
                "39=Hand clap", "40=14\" Pearl snare edge", "41=16\" Pearl floor tom", "43=16\" Pearl floor tom edge",
                "45=12\" Pearl tom", "47=12\" Pearl tom edge",
                "42=13\" Sabian hi-hat closed", "44=13\" Sabian hi-hat pedal", "46=13\" Sabian hi-hat half-open",
                "48=13\" Sabian hi-hat swish",
                "49=16\" Sabian AA crash", "50=16\" Sabian AA crash choke", "51=20\" Sabian AAX ride",
                "52=20\" Sabian AAX ride choke", "53=20\" Sabian AAX ride bell", "59=20\" Sabian AAX ride shank",
                "55=10\" Zildjian splash", "57=17\" Sabian AAX crash", "58=17\" Sabian AAX crash choke",
                "60=22\" Paiste crash", "62=18\" Wuhan china",
                "54=Tambourine", "56=Cowbell", "61=Maraca");
        kit("avl-red-zeppelin",
                "35=Stick click", "36=26\" Ludwig kick", "37=14\" Ludwig snare cross-stick", "38=14\" Ludwig snare",
                "39=Hand clap", "40=14\" Ludwig snare edge", "41=16\" Ludwig floor tom", "43=16\" Ludwig floor tom edge",
                "45=14\" Ludwig tom", "47=14\" Ludwig tom edge",
                "42=13\" Sabian hi-hat closed", "44=13\" Sabian hi-hat pedal", "46=13\" Sabian hi-hat half-open",
                "48=13\" Sabian hi-hat swish",
                "49=20\" Zildjian crash", "50=20\" Zildjian crash choke", "51=24\" Zildjian ride",
                "52=24\" Zildjian ride choke", "53=24\" Zildjian ride bell", "59=24\" Zildjian ride shank",
                "55=10\" Zildjian splash", "57=17\" Zildjian crash", "58=17\" Zildjian crash choke",
                "60=22\" Paiste crash", "62=18\" Wuhan china",
                "54=Tambourine", "56=Cowbell", "61=Maraca");
        String[] blondeBop = {
                "35=Stick click", "36=18\" Tama kick", "37=13\" Tama snare cross-stick", "38=13\" Tama snare",
                "39=Hand clap", "40=13\" Tama snare edge", "41=14\" Tama floor tom", "43=14\" Tama floor tom edge",
                "45=10\" Tama tom", "47=10\" Tama tom edge",
                "42=13\" Zildjian hi-hat closed", "44=13\" Zildjian hi-hat pedal", "46=Zildjian hi-hat half-open",
                "48=13\" Zildjian hi-hat swish",
                "49=16\" Paiste 2002 crash", "50=16\" Paiste 2002 crash choke", "51=20\" Sabian AAX ride",
                "52=20\" Sabian AAX ride choke", "53=20\" Sabian AAX ride bell", "59=20\" Sabian AAX ride shank",
                "55=10\" Zildjian splash", "57=17\" Sabian AAX crash", "58=17\" Sabian AAX crash choke",
                "60=18\" Wuhan china",
                "54=Tambourine", "56=LP cowbell", "61=Gon Bops shakers" };
        kit("avl-blonde-bop", blondeBop);
        kit("avl-blonde-bop-hr", blondeBop);
        kit("salamander",
                "35=Kick 1", "36=Kick 2", "37=Snare 2, snares off", "38=Snare 2", "39=Snare 1, snares off",
                "40=Snare 1", "41=Snare cross-stick", "43=Low tom", "45=High tom",
                "42=Hi-hat (pedal sets openness)", "44=Hi-hat foot", "46=Hi-hat open",
                "48=Ride 2", "49=Ride 2 bell", "50=Ride 2 crash", "51=Ride 2 choke", "52=Ride 1", "53=Ride 1 bell",
                "55=Crash 1", "54=Crash 1 choke", "57=Crash 2", "56=Crash 2 choke", "62=Crash 3",
                "59=China 1", "58=China 1 choke", "60=China 2", "61=China 2 choke", "63=Splash",
                "47=Cowbell", "64=Bell chimes");
        kit("big-rusty",
                "35=24\" Szpaderski kick, second", "36=24\" Szpaderski kick",
                "37=14\" Szpaderski snare cross-stick", "38=14\" Szpaderski snare", "39=14\" Szpaderski snare edge",
                "40=14\" Szpaderski snare rimshot", "76=Snare brush dig",
                "73=Snare brush stir, long", "74=Snare brush stir, short", "75=Snare brush flutter",
                "41=22\" RMIF kick played as a tom", "43=18\" Szpaderski tom", "45=15\" Szpaderski tom",
                "47=14\" Szpaderski tom", "81=18\" tom brush dig",
                "78=18\" tom brush stir, long", "79=18\" tom brush stir, short", "80=18\" tom brush flutter",
                "42=14\" Sabian HHX Evolution hi-hat closed", "44=14\" Sabian HHX Evolution hi-hat pedal",
                "46=14\" Sabian HHX Evolution hi-hat (pedal sets openness)",
                "54=14\" Sabian HHX Evolution hi-hat closed, shank", "56=14\" Sabian HHX Evolution hi-hat splash",
                "58=14\" Sabian HHX Evolution hi-hat shank (pedal sets openness)",
                "51=22\" Sabian Big & Ugly King ride", "52=22\" Sabian Big & Ugly King ride, crashed",
                "53=22\" Sabian Big & Ugly King ride bell", "55=22\" Sabian Big & Ugly King ride choke",
                "49=17\" Sabian AAX V-Crash {SABIAN AAX/V-CRASH}", "50=17\" Sabian AAX V-Crash choke {SABIAN AAX CHOKE/V-CRASH}",
                "57=18\" Sabian HHX Evolution china", "59=18\" Sabian HHX Evolution china choke",
                "60=19\" sizzle ride", "61=19\" sizzle ride, crashed", "62=19\" sizzle ride bell",
                "63=19\" sizzle ride choke",
                "64=17\" sizzle crash, ridden", "65=17\" sizzle crash", "67=17\" sizzle crash bell",
                "69=17\" sizzle crash choke",
                "71=Cymbal stack (Trowa 21\" ride, 16\" crash, Polmuz 14\" hat) {TROWA \u00b7 POLMUZ/STACK}",
                "72=Cymbal stack edge (Trowa 21\" ride, 16\" crash, Polmuz 14\" hat) {TROWA \u00b7 POLMUZ/STACK EDGE}");
        kit("swirly",
                "35=Cajon played as a kick", "36=20\" marching kick", "38=Snare", "40=Snare edge", "39=Snare brush dig",
                "60=Snare brush stir, slow", "64=Snare brush stir, fast", "62=Snare brush stir, muted",
                "61=Snare brush flutter", "63=Snare brush flutter 2",
                "41=16\" floor tom", "43=13\" tom", "45=12\" tom", "47=10\" tom", "48=8\" tom",
                "42=Hi-hat tight", "44=Hi-hat foot", "46=Hi-hat (pedal sets openness)", "54=Hi-hat splash",
                "49=Crash", "51=Ride", "55=Splash", "53=China", "57=Broken crash", "59=Cracked splash",
                "66=Cowbell", "70=Darbouka", "65=Djembe", "69=Low bongo", "71=High bongo");
        kit("unruly",
                "36=20\" marching kick with snare wires",
                "25=22\" snare cross-stick", "26=22\" snare", "27=22\" snare edge", "28=22\" snare rimshot",
                "37=14\" snare cross-stick", "38=14\" snare", "39=14\" snare edge", "40=14\" snare rimshot",
                "61=13\" snare cross-stick", "62=13\" snare", "63=13\" snare edge", "64=13\" snare rimshot",
                "41=22\" snare played as a tom", "43=22\" snare played as a tom, edge",
                "45=14\" snare played as a tom", "47=13\" snare played as a tom",
                "42=14\" hi-hat closed", "44=14\" hi-hat pedal", "46=14\" hi-hat (pedal sets openness)",
                "54=14\" hi-hat closed, shank", "56=14\" hi-hat splash",
                "58=14\" hi-hat shank (pedal sets openness)",
                "51=20\" ride", "52=20\" ride choke", "53=20\" ride bell", "55=20\" ride edge",
                "49=16\" crash", "50=16\" crash choke", "57=16\" crash bow",
                "59=Low woodblock", "60=High woodblock");
        kit("muldjord",
                "35=Tama Superstar kick, left", "36=Tama Superstar kick, right", "38=Tama Superstar snare",
                "37=Tama Superstar snare rimshot", "48=Tama Superstar tom 1", "47=Tama Superstar tom 2",
                "45=Tama Superstar tom 3", "41=Tama Superstar floor tom",
                "42=Hi-hat closed", "46=Hi-hat open",
                "59=Ride, left", "55=Ride bell, left", "51=Ride, right", "53=Ride bell, right",
                "49=Crash, left", "57=Crash, right", "52=China");
        kit("naked",
                "36=22\" Yamaha Recording Custom kick", "37=Snare cross-stick", "38=Snare 1", "40=Snare 2",
                "48=10\" Yamaha Recording Custom tom", "47=12\" Yamaha Recording Custom tom",
                "45=13\" Yamaha Recording Custom tom", "43=14\" Yamaha Recording Custom tom",
                "41=16\" Yamaha Recording Custom floor tom",
                "42=Hi-hat tight", "54=Hi-hat closed", "56=Hi-hat half-open", "46=Hi-hat open", "44=Hi-hat pedal",
                "51=Ride", "53=Ride bell", "49=Crash 1", "58=Crash 1 bell", "57=Crash 2", "59=Crash 2 bell",
                "55=Splash", "52=China");
        kit("sams-sonor",
                "36=Sonor Force 3001 kick", "38=Sonor snare, left hand", "40=Sonor snare, right hand",
                "37=Sonor snare, extra hit", "39=Sonor snare, extra hit 2",
                "48=Sonor snare, snares off, left hand", "50=Sonor snare, snares off, right hand",
                "45=Sonor high tom", "43=Sonor low tom", "47=Tom stick clicks",
                "42=Hi-hat closed", "44=Hi-hat pedal", "56=Hi-hat half-open", "46=Hi-hat open", "58=Hi-hat open, tip",
                "49=Crash", "52=Crash, tip", "51=Ride", "53=Ride bell");
        kit("sm-drums",
                "36=Kick", "37=Side stick", "38=Hybrid snare 3", "40=Hybrid snare 2", "41=Hybrid snare 1",
                "39=Hybrid snare rimshot", "64=Snare 65", "52=Snare 65 NR", "53=Snare 67 NR", "65=Snare rimshot",
                "48=Tom 1 (highest)", "47=Tom 2", "45=Tom 3", "43=Tom 4 (floor)",
                "42=Hi-hat tight", "44=Hi-hat loose", "46=Hi-hat open", "51=Hi-hat closed to open",
                "50=Hi-hat foot", "49=Hi-hat foot, open",
                "54=13\" crash", "55=15\" crash", "56=16\" crash", "57=17\" crash", "58=China",
                "60=17\" ride", "61=17\" ride bell", "62=20\" ride", "63=20\" ride bell");
        kit("virtuosity",
                "36=Kick", "37=Snare stick shot", "38=Snare", "39=Snare off-centre", "40=Snare rimshot",
                "85=Snare stick shot 2", "86=Snare muted", "87=Snare half-open", "88=Snare cross-stick",
                "93=Snare buzz", "95=Snare flam", "96=Snare roll",
                "48=High tom", "50=High tom off-centre", "41=Low tom", "43=Low tom off-centre",
                "45=Low tom rimshot", "47=Low tom cross-stick", "89=Low tom muted", "91=Low tom half-open",
                "42=Hi-hat closed", "46=Hi-hat open (pedal sets openness)", "44=Hi-hat pedal", "92=Hi-hat splash",
                "49=Crash", "57=Crash sizzle", "51=Ride", "53=Ride bell", "59=Flat ride", "55=Flat ride crash",
                "54=Tambourine", "56=Cowbell", "58=Vibraslap", "60=High bongo", "61=Low bongo",
                "62=High conga, muted", "63=High conga, open", "64=Low conga", "67=High agogo", "68=Low agogo",
                "69=Cabasa", "70=Shaker", "71=Short whistle", "72=Long whistle", "73=Short guiro", "74=Long guiro",
                "75=Claves", "80=Triangle, muted", "81=Triangle, open", "82=Shaker 2", "83=Jingle bells",
                "84=Bell tree");
    }

    /**
     * Kit note -> name for a store kit; empty for others. A name may end with
     * "{TOP/BOTTOM}": hand-picked wording for the pad lettering where the
     * automatic split reads badly (PadLettering). Use PadLettering.plainName
     * to show it as text.
     */
    static Map<Integer, String> forKit(String kitId) {
        String[] e = kitId == null ? null : BY_KIT.get(kitId);
        if (e == null) return Collections.emptyMap();
        Map<Integer, String> m = new HashMap<>();
        for (String s : e) {
            int eq = s.indexOf('=');
            m.put(Integer.parseInt(s.substring(0, eq)), s.substring(eq + 1));
        }
        return m;
    }

    static boolean has(String kitId) {
        return BY_KIT.containsKey(kitId);
    }

    private KitSoundNames() {}
}
