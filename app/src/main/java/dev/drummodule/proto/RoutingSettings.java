package dev.drummodule.proto;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Output routing for the audio interface (one setting for the whole app, not
 * per kit): which outputs the main mix uses, and where each pad, the click
 * and the play-along audio go. Separate outputs only exist on direct USB;
 * on phone audio everything plays through the main mix.
 *
 * A destination is MAIN, or a 0-based interface channel (a stereo pair from
 * there), OR'ed with MONO for that single output (KitMixer's encoding).
 */
final class RoutingSettings {
    static final int MAIN = -1, MONO = 0x100;
    static final int SRC_CLICK = 0, SRC_PLAYALONG = 1, SOURCES = 2;
    static final String[] SOURCE_NAMES = { "Click", "Play-along" };

    /** Outputs listed before an interface has been seen. */
    static final int DEFAULT_OUTPUTS = 8;

    int mainFirst;                                           // 0 = outputs 1-2
    final int[] padDest = new int[MixerSettings.COUNT];
    final boolean[] padAlsoMain = new boolean[MixerSettings.COUNT];
    final int[] srcDest = new int[SOURCES];
    final boolean[] srcAlsoMain = new boolean[SOURCES];

    private static final String P_ROUTING = "routing", P_OLD_PAIR = "usbPair", P_SEEN = "usbOutputsSeen";
    private final SharedPreferences prefs;

    RoutingSettings(SharedPreferences prefs) {
        this.prefs = prefs;
        load();
    }

    private void load() {
        // Before routing existed, the USB panel had an "Outputs" pair choice.
        mainFirst = Math.max(0, prefs.getInt(P_OLD_PAIR, 0)) * 2;
        for (int c = 0; c < padDest.length; c++) padDest[c] = MAIN;
        for (int s = 0; s < SOURCES; s++) srcDest[s] = MAIN;
        String json = prefs.getString(P_ROUTING, null);
        if (json == null) return;
        try {
            JSONObject o = new JSONObject(json);
            mainFirst = Math.max(0, o.optInt("main", mainFirst));
            readRoutes(o.optJSONArray("pads"), padDest, padAlsoMain);
            readRoutes(o.optJSONArray("sources"), srcDest, srcAlsoMain);
        } catch (JSONException ignored) {
            // Keep the defaults.
        }
    }

    private static void readRoutes(JSONArray a, int[] dest, boolean[] also) {
        if (a == null) return;
        for (int i = 0; i < dest.length && i < a.length(); i++) {
            JSONObject r = a.optJSONObject(i);
            if (r == null) continue;
            dest[i] = r.optInt("dest", MAIN);
            also[i] = r.optBoolean("alsoMain", false);
        }
    }

    void save() {
        try {
            JSONObject o = new JSONObject().put("main", mainFirst);
            o.put("pads", writeRoutes(padDest, padAlsoMain));
            o.put("sources", writeRoutes(srcDest, srcAlsoMain));
            prefs.edit().putString(P_ROUTING, o.toString()).apply();
        } catch (JSONException ignored) {
            // Not thrown for ints and booleans.
        }
    }

    private static JSONArray writeRoutes(int[] dest, boolean[] also) throws JSONException {
        JSONArray a = new JSONArray();
        for (int i = 0; i < dest.length; i++) a.put(new JSONObject().put("dest", dest[i]).put("alsoMain", also[i]));
        return a;
    }

    void apply() {
        NativeEngine.mixSetMainOutput(mainFirst);
        for (int c = 0; c < padDest.length; c++) NativeEngine.mixSetRoute(c, padDest[c], padAlsoMain[c]);
        for (int s = 0; s < SOURCES; s++) NativeEngine.mixSetSourceRoute(s, srcDest[s], srcAlsoMain[s]);
    }

    /** Outputs to offer: the interface's own count once direct USB has run, else a guess. */
    int outputsToOffer() {
        int now = NativeEngine.outputChannels();
        int seen = prefs.getInt(P_SEEN, 0);
        if (now > 2 && now != seen) {
            prefs.edit().putInt(P_SEEN, now).apply();
            seen = now;
        }
        int n = seen > 2 ? seen : DEFAULT_OUTPUTS;
        // Never hide a destination that is already chosen.
        n = Math.max(n, mainFirst + 2);
        for (int d : padDest) n = Math.max(n, needed(d));
        for (int d : srcDest) n = Math.max(n, needed(d));
        return Math.min(n, 64);
    }

    static int needed(int dest) {
        if (dest == MAIN) return 0;
        return (dest & 0xFF) + ((dest & MONO) != 0 ? 1 : 2);
    }

    /** Whether anything is routed off the main mix. */
    boolean anySeparate() {
        for (int d : padDest) if (d != MAIN) return true;
        for (int d : srcDest) if (d != MAIN) return true;
        return false;
    }

    static String destLabel(int dest) {
        if (dest == MAIN) return "Main mix";
        int ch = dest & 0xFF;
        if ((dest & MONO) != 0) return "Output " + (ch + 1);
        return "Outputs " + (ch + 1) + "-" + (ch + 2);
    }

    /** Destinations for a menu: main, then stereo pairs, then single outputs. */
    static int[] destinations(int outputs) {
        int pairs = outputs / 2;
        int[] d = new int[1 + pairs + outputs];
        int i = 0;
        d[i++] = MAIN;
        for (int p = 0; p < pairs; p++) d[i++] = p * 2;
        for (int c = 0; c < outputs; c++) d[i++] = c | MONO;
        return d;
    }
}
