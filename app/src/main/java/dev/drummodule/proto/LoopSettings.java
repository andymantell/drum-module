package dev.drummodule.proto;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Loops tab settings, saved in prefs (keys loop*). Tempo is the click's (ClickSettings). */
final class LoopSettings {
    static final int MODE_LOOP = 0, MODE_SONG = 1;
    static final int[] FILL_EVERY = { 0, 2, 4, 8, 16 };

    private final SharedPreferences prefs;
    int mode;
    String grooveId;
    final LoopArranger.Options options = new LoopArranger.Options();
    int dynamics; // percent, 50..130
    boolean clickAlong;
    List<LoopArranger.Section> sections = new ArrayList<>();

    LoopSettings(SharedPreferences prefs) {
        this.prefs = prefs;
        mode = prefs.getInt("loopMode", MODE_LOOP);
        grooveId = Grooves.byIdOrDefault(prefs.getString("loopGroove", null)).id;
        options.fillEvery = prefs.getInt("loopFillEvery", 4);
        options.fillIntoSection = prefs.getBoolean("loopFillInto", true);
        options.fillLength = prefs.getInt("loopFillLength", LoopArranger.FILL_MIXED);
        options.crashOnSection = prefs.getBoolean("loopCrashSection", true);
        options.crashAfterFill = prefs.getBoolean("loopCrashFill", true);
        options.humanize = prefs.getBoolean("loopHumanize", true);
        options.repeat = prefs.getBoolean("loopRepeat", true);
        dynamics = Math.max(50, Math.min(130, prefs.getInt("loopDynamics", 100)));
        clickAlong = prefs.getBoolean("loopClickAlong", false);
        sections = parseSections(prefs.getString("loopSections", null));
        if (sections.isEmpty()) sections = LoopArranger.template(0);
    }

    void save() {
        prefs.edit()
                .putInt("loopMode", mode)
                .putString("loopGroove", grooveId)
                .putInt("loopFillEvery", options.fillEvery)
                .putBoolean("loopFillInto", options.fillIntoSection)
                .putInt("loopFillLength", options.fillLength)
                .putBoolean("loopCrashSection", options.crashOnSection)
                .putBoolean("loopCrashFill", options.crashAfterFill)
                .putBoolean("loopHumanize", options.humanize)
                .putBoolean("loopRepeat", options.repeat)
                .putInt("loopDynamics", dynamics)
                .putBoolean("loopClickAlong", clickAlong)
                .putString("loopSections", sectionsJson(sections))
                .apply();
    }

    static String sectionsJson(List<LoopArranger.Section> list) {
        JSONArray a = new JSONArray();
        try {
            for (LoopArranger.Section s : list) {
                JSONObject o = new JSONObject();
                o.put("name", s.name);
                o.put("bars", s.bars);
                o.put("groove", s.grooveId);
                a.put(o);
            }
        } catch (Exception ignored) {
            // JSONObject.put only throws for non-finite numbers
        }
        return a.toString();
    }

    static List<LoopArranger.Section> parseSections(String json) {
        List<LoopArranger.Section> out = new ArrayList<>();
        if (json == null) return out;
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new LoopArranger.Section(o.optString("name", "Verse"),
                        Math.max(1, Math.min(64, o.optInt("bars", 8))),
                        Grooves.byIdOrDefault(o.optString("groove", null)).id));
            }
        } catch (Exception e) {
            out.clear();
        }
        return out;
    }
}
