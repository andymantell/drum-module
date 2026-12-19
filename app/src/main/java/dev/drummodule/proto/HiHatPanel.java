package dev.drummodule.proto;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Setup > Hi-hat pedal: a live picture of the pedal (raw CC from the module
 * and CC4 as the kit hears it, with the kit's open-to-closed zones), a guided
 * open/closed calibration, draggable open and closed stops and "closed from"
 * point, a curve, and foot chick / splash handling.
 */
final class HiHatPanel {
    interface Host {
        /** The pedal CC the current mapping turns into CC4 (4 if none), and whether it is inverted. */
        int mappedPedalCc();

        boolean mappedPedalInverted();

        /** Hi-hat splits: module pad note -> {open app note, closed app note}. */
        Map<Integer, int[]> hiHatSplits();

        /** The app note a module pad note plays (no split). */
        int appNoteFor(int padNote);

        /** The loaded kit's note for an app note. */
        int kitNote(int appNote);

        /** Kit note of the half-open band (from closedFrom / 2 to closedFrom), -1 = none. */
        int halfOpenKitNote();

        /** Whether the loaded kit has a synthesised hi-hat model. */
        boolean synthHatAvailable();

        /** Whether the loaded kit plays its synthesised hi-hat. */
        boolean synthHatOn();

        void setSynthHatOn(boolean on);

        /** Push the settings to the engine (the splash note depends on the kit). */
        void apply();

        void status(String message);
    }

    private static final int MAX_DOTS = 24;
    /** Lowest CLOSED FROM calibration step 3 accepts (about 10% of the travel). */
    static final int MIN_CLOSED_FROM = 13;
    private static final int STEP_IDLE = 0, STEP_PUMP = 1, STEP_OPEN = 2, STEP_CLOSED_STOP = 3, STEP_CLOSED_POINT = 4;
    /** Raw pedal value read at the "Foot off" step. */
    private int footOffRaw = -1;
    /**
     * Hi-hat hits since the current calibration step started. The xD3 sends its
     * pedal CC (CC1) with hi-hat hits rather than as the pedal moves (2026-12-19:
     * foot off and fully down both read the last value, 127), so each step asks
     * for a hit and takes the pedal value from it.
     */
    private int stepHits;
    /** Why Next didn't move on, shown under the step until the next step or tap. */
    private String stepError;

    private final Context ctx;
    private final Host host;
    private final HiHatSettings s;

    private HiHatPedalView graph;
    private TextView nowText, nowSub, stepPrompt, stepSub, calText, footText, splashText;
    private Button startButton, nextButton, skipButton, cancelButton, resetButton, flipButton;
    private Spinner curveSpinner;
    private CheckBox splashBox, blendBox, synthBox;
    private View synthSection;
    private SeekBar splashBar;
    private TextView splashMsText;
    private boolean updating;

    // Calibration state.
    private int step = STEP_IDLE;
    private final int[] ccMin = new int[128], ccMax = new int[128];
    private int detectedCc = -1;

    // Live state.
    private long since = -1;
    private final List<int[]> dots = new ArrayList<>(); // {cc4, closed 0/1}
    private final TreeMap<Integer, int[]> footSeen = new TreeMap<>(); // pad -> {count, last vel, last cc4}
    private int seenLo = -1, seenHi = -1;
    private String lastZonesKey = "";

    HiHatPanel(Context ctx, Host host, HiHatSettings settings) {
        this.ctx = ctx;
        this.host = host;
        this.s = settings;
    }

    // ------------------------------------------------------------------ view

    void buildPage(LinearLayout col) {
        col.addView(Skin.hint(ctx, "Move the pedal and watch the red needle. Line it up with what your foot feels. "
                + "Some modules (the xD3) only send the pedal with a hit: if the needle doesn't move, hit the hi-hat."));

        LinearLayout live = Skin.card(ctx);
        nowText = Skin.heading(ctx, "", 20);
        live.addView(nowText);
        nowSub = Skin.hint(ctx, "");
        live.addView(nowSub);
        graph = new HiHatPedalView(ctx);
        graph.setListener(new HiHatPedalView.Listener() {
            @Override
            public void openStopMoved(int raw, boolean done) {
                ensureCalibratedForDrag();
                s.openRaw = raw;
                changed(done);
            }

            @Override
            public void closedStopMoved(int raw, boolean done) {
                ensureCalibratedForDrag();
                s.closedRaw = raw;
                changed(done);
            }

            @Override
            public void closedFromMoved(int cc4, boolean done) {
                s.closedFrom = cc4;
                changed(done);
            }
        });
        live.addView(graph, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Skin.dp(270)));
        live.addView(Skin.hint(ctx, "Top bar: drag OPEN and CLOSED to your pedal's real stops. Bottom bar: drag "
                + "CLOSED FROM to where hits start sounding closed. Dots are recent hits, orange if closed."));
        col.addView(section("Live pedal", live));

        LinearLayout cal = Skin.card(ctx);
        stepPrompt = Skin.heading(ctx, "", 16);
        cal.addView(stepPrompt);
        stepSub = Skin.hint(ctx, "");
        cal.addView(stepSub);
        startButton = Skin.primary(Skin.button(ctx, "Start calibration", v -> startCalibration()));
        cal.addView(startButton);
        LinearLayout row = Skin.row(ctx, 8);
        nextButton = Skin.primary(Skin.button(ctx, "Next", v -> nextStep()));
        skipButton = Skin.button(ctx, "Skip", v -> skipStep());
        cancelButton = Skin.outline(Skin.button(ctx, "Cancel", v -> cancelCalibration()));
        for (Button b : new Button[] { nextButton, skipButton, cancelButton })
            row.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        cal.addView(row);

        LinearLayout curveRow = Skin.row(ctx, 8);
        curveRow.addView(Skin.text(ctx, "Curve", 13, Skin.regular, Skin.BODY2),
                new LinearLayout.LayoutParams(Skin.dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        curveSpinner = new Spinner(ctx);
        curveSpinner.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item,
                HiHatSettings.CURVE_NAMES));
        curveSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (updating || position == s.curve) return;
                s.curve = position;
                changed(true);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        curveRow.addView(curveSpinner, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        cal.addView(curveRow);
        cal.addView(Skin.hint(ctx, "Stays open longer closes near the bottom of the travel; Closes sooner, near the "
                + "top. Applies once calibrated."));
        calText = Skin.readout(ctx);
        cal.addView(calText);
        flipButton = Skin.outline(Skin.button(ctx, "Open and closed are backwards: flip", v -> flipDirection()));
        cal.addView(flipButton);
        resetButton = Skin.outline(Skin.button(ctx, "Reset hi-hat pedal settings", v -> {
            cancelCalibration();
            s.reset();
            changed(true);
            host.status("Hi-hat pedal settings reset");
        }));
        cal.addView(resetButton);
        col.addView(section("Calibrate", cal));

        LinearLayout blendCard = Skin.card(ctx);
        blendBox = new CheckBox(ctx);
        blendBox.setText("Blend between the kit's openings");
        blendBox.setOnCheckedChangeListener((b, on) -> {
            if (updating) return;
            s.blend = on;
            changed(true);
        });
        Skin.styleTree(blendBox);
        blendCard.addView(blendBox);
        blendCard.addView(Skin.hint(ctx, "Each hit mixes the two recorded openings either side of the pedal, "
                + "so the sound moves smoothly from open to closed instead of stepping between the bands above "
                + "(one band per opening the kit recorded). Works with any kit; kits with more openings (Kits "
                + "shows how many) sound smoother. Off: each hit plays the nearest opening."));
        col.addView(section("Blend", blendCard));

        LinearLayout synthCard = Skin.card(ctx);
        synthBox = new CheckBox(ctx);
        synthBox.setText("Synthesised hi-hat");
        synthBox.setOnCheckedChangeListener((b, on) -> {
            if (updating) return;
            host.setSynthHatOn(on);
        });
        Skin.styleTree(synthBox);
        synthCard.addView(synthBox);
        synthCard.addView(Skin.hint(ctx, "Plays a hi-hat rebuilt from measurements of this kit's own hi-hat "
                + "instead of its recordings, so every pedal position is its own hat, from tight to fully open. "
                + "Only for kits we have measured. Applies to the hi-hat pads; the foot chick still plays the kit's "
                + "sample and stops the ring."));
        synthSection = section("Synthesised hi-hat", synthCard);
        col.addView(synthSection);

        LinearLayout foot = Skin.card(ctx);
        footText = Skin.body(ctx, "");
        foot.addView(footText);
        splashBox = new CheckBox(ctx);
        splashBox.setText("Make foot splashes in the app");
        splashBox.setOnCheckedChangeListener((b, on) -> {
            if (updating) return;
            s.splashOn = on;
            changed(true);
        });
        Skin.styleTree(splashBox);
        foot.addView(splashBox);
        LinearLayout msRow = Skin.row(ctx, 8);
        msRow.addView(Skin.text(ctx, "Window", 13, Skin.regular, Skin.BODY2),
                new LinearLayout.LayoutParams(Skin.dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        splashBar = new SeekBar(ctx);
        splashBar.setContentDescription("Splash window");
        splashBar.setMax(450); // 50..500 ms
        Skin.seekBar(splashBar);
        splashMsText = Skin.text(ctx, "", 12, Skin.mono, Skin.INK);
        splashMsText.setGravity(Gravity.END);
        splashBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int p, boolean fromUser) {
                if (!fromUser || updating) return;
                s.splashMs = 50 + p;
                splashMsText.setText(s.splashMs + " ms");
                changed(false);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {}

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                changed(true);
            }
        });
        msRow.addView(splashBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        msRow.addView(splashMsText, new LinearLayout.LayoutParams(Skin.dp(56), ViewGroup.LayoutParams.WRAP_CONTENT));
        foot.addView(msRow);
        splashText = Skin.hint(ctx, "");
        foot.addView(splashText);
        foot.addView(Skin.hint(ctx, "Try a few splashes first. Only turn on app splashes if no splash note shows up "
                + "above. They play the open hi-hat, louder the faster you lift. Set chick volume in Velocity check."));
        col.addView(section("Foot chick and splash", foot));
        refresh();
    }

    private LinearLayout section(String label, View... views) {
        LinearLayout l = Skin.column(ctx, 6);
        l.addView(Skin.label(ctx, label));
        for (View v : views) l.addView(v);
        return l;
    }

    // ------------------------------------------------------------------ live

    /** Call when the page is shown. */
    void onShown() {
        since = NativeEngine.hitsSince(Long.MAX_VALUE)[0];
        seenLo = seenHi = -1;
        lastZonesKey = "";
        refresh();
    }

    /** UI thread, about 60 times a second while the page is visible. */
    void tick() {
        int pedalCc = currentPedalCc();
        int raw = pedalCc >= 0 ? NativeEngine.ccValue(pedalCc) : -1;
        int[] st = NativeEngine.hiHatState();
        int cc4 = raw >= 0 ? st[1] : -1;
        if (raw >= 0) {
            seenLo = seenLo < 0 ? raw : Math.min(seenLo, raw);
            seenHi = Math.max(seenHi, raw);
        }

        if (step == STEP_PUMP) trackAllCcs();

        if (since >= 0) {
            long[] h = NativeEngine.hitsSince(since);
            since = h[0];
            for (int i = 1; i < h.length; i++) {
                int pedal = (int) (h[i] >> 24) & 0x7F;
                int note = (int) (h[i] >> 16) & 0x7F;
                int vel = (int) (h[i] >> 8) & 0x7F;
                if (isHiHatPad(note)) {
                    if (step != STEP_IDLE) stepHits++;
                    dots.add(new int[] { pedal, pedal >= s.closedFrom ? 1 : 0 });
                    while (dots.size() > MAX_DOTS) dots.remove(0);
                    pushDots();
                } else if (host.appNoteFor(note) == 44) {
                    int[] f = footSeen.get(note);
                    if (f == null) footSeen.put(note, f = new int[3]);
                    f[0]++;
                    f[1] = vel;
                    f[2] = pedal;
                    showFoot(st[3]);
                }
            }
        }

        graph.setLive(raw, cc4, seenLo, seenHi);
        String zones = zonesKey();
        if (!zones.equals(lastZonesKey)) updateZones();
        showNow(pedalCc, raw, cc4);
        splashText.setText(s.splashOn ? "App splashes played: " + st[3] : "");
        if (step != STEP_IDLE) showStep();
    }

    private void showNow(int pedalCc, int raw, int cc4) {
        if (raw < 0) {
            nowText.setText(pedalCc >= 0 ? "Move the hi-hat pedal" : "No pedal found yet");
            nowSub.setText(pedalCc >= 0 ? "Waiting for CC" + pedalCc + " from the module." : "Run the calibration below.");
            return;
        }
        nowText.setText(soundAt(cc4) + " · " + percentClosed(cc4) + "% closed");
        nowSub.setText("Module sends CC" + pedalCc + " = " + raw + ", the kit hears CC4 = " + cc4
                + (s.calibrated() ? "" : " (not calibrated)"));
    }

    private static int percentClosed(int cc4) {
        return Math.round(cc4 * 100f / 127f);
    }

    private boolean isHiHatPad(int padNote) {
        if (host.hiHatSplits().containsKey(padNote)) return true;
        int a = host.appNoteFor(padNote);
        return a == 42 || a == 46;
    }

    private void pushDots() {
        int[] p = new int[dots.size()];
        boolean[] closed = new boolean[dots.size()];
        for (int i = 0; i < p.length; i++) {
            p[i] = dots.get(i)[0];
            closed[i] = dots.get(i)[1] != 0;
        }
        graph.setHits(p, closed);
    }

    private void showFoot(int splashes) {
        if (footSeen.isEmpty()) {
            footText.setText("No foot notes yet. Close the pedal with your foot (a chick), then try a splash.");
            return;
        }
        StringBuilder sb = new StringBuilder("Foot notes from the module:");
        for (Map.Entry<Integer, int[]> e : footSeen.entrySet())
            sb.append("\nnote ").append(e.getKey()).append(": ").append(e.getValue()[0])
                    .append(e.getValue()[0] == 1 ? " hit" : " hits").append(", last velocity ")
                    .append(e.getValue()[1]).append(" at ").append(percentClosed(e.getValue()[2])).append("% closed");
        footText.setText(sb);
    }

    // ------------------------------------------------------------------ zones

    private int[] splitNotes() {
        for (int[] v : host.hiHatSplits().values()) return v;
        return null;
    }

    private static final int BAND_NONE = -1, BAND_OPEN = 0, BAND_HALF = 1, BAND_CLOSED = 2;

    /** Which sound a split plays at this CC4, as the engine picks it (DrumEngine::mapNote). */
    private int bandAt(int[] split, int cc4) {
        if (split == null) return BAND_NONE;
        if (cc4 >= s.closedFrom) return BAND_CLOSED;
        return host.halfOpenKitNote() >= 0 && cc4 >= s.closedFrom / 2 ? BAND_HALF : BAND_OPEN;
    }

    private int keyFor(int[] split, int band) {
        if (band == BAND_NONE) return host.kitNote(46);
        if (band == BAND_HALF) return host.halfOpenKitNote();
        return host.kitNote(band == BAND_CLOSED ? split[1] : split[0]);
    }

    /** One opening as the engine plays it (NativeEngine.hiHatLadder). */
    private static final class Opening {
        final float pos; // pedal (CC4) value where it plays alone
        final int key;
        final String name;

        Opening(float pos, int key, String name) {
            this.pos = pos;
            this.key = key;
            this.name = name;
        }
    }

    /**
     * The hi-hat's openings, open to closed, placed along the pedal, or an empty
     * list when the engine has no ladder for this kit (it then plays bandAt's
     * single key). Every hit goes through them: blend on mixes the two either
     * side of the pedal, off plays the nearest.
     */
    private List<Opening> openings() {
        List<Opening> out = new ArrayList<>();
        int[] split = splitNotes();
        if (split == null) return out;
        String text = NativeEngine.hiHatLadder(host.kitNote(split[0]), host.halfOpenKitNote(), host.kitNote(split[1]));
        if (text == null) return out;
        for (String line : text.split("\n")) {
            String[] f = line.split("\\|", -1);
            if (f.length < 3) continue;
            try {
                float pos = Integer.parseInt(f[0]) / 1000f * s.closedFrom;
                int key = Integer.parseInt(f[1]);
                out.add(new Opening(pos, key, f[2]));
            } catch (NumberFormatException ignored) {
            }
        }
        for (int i = 0; i < out.size(); i++) {
            Opening o = out.get(i);
            if (o.name.isEmpty()) {
                String n = i == 0 ? "open" : i == out.size() - 1 ? "closed" : "opening " + (i + 1);
                out.set(i, new Opening(o.pos, o.key, n));
            }
        }
        return out.size() >= 2 ? out : new ArrayList<>();
    }

    private static String cap(String n) {
        return n.isEmpty() ? n : Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    /** Where a band of the ladder starts: halfway from the previous opening. */
    private static int bandStart(List<Opening> o, int i) {
        return i == 0 ? 0 : Math.round((o.get(i - 1).pos + o.get(i).pos) / 2f + 0.5f);
    }

    private String zonesKey() {
        int[] split = splitNotes();
        int openKey = host.kitNote(split != null ? split[0] : 46);
        int closedKey = split != null ? host.kitNote(split[1]) : -1;
        String ladder = split != null ? NativeEngine.hiHatLadder(openKey, host.halfOpenKitNote(), closedKey) : "";
        return ladder + "/" + s.blend + "/" + openKey + "/" + closedKey + "/" + host.halfOpenKitNote() + "/"
                + s.closedFrom + "/" + java.util.Arrays.toString(NativeEngine.kitPedalZones(openKey))
                + java.util.Arrays.toString(closedKey >= 0 ? NativeEngine.kitPedalZones(closedKey) : new int[0]);
    }

    /** What plays at this CC4: the zone name and kit note. */
    private String soundAt(int cc4) {
        List<Opening> o = openings();
        if (!o.isEmpty()) {
            int i = 0;
            while (i + 1 < o.size() && cc4 > o.get(i + 1).pos) i++;
            Opening a = o.get(i);
            if (i + 1 >= o.size() || cc4 <= a.pos) return cap(a.name) + " (" + a.key + ")";
            Opening b = o.get(i + 1);
            float t = (cc4 - a.pos) / Math.max(0.001f, b.pos - a.pos);
            if (!s.blend) {
                Opening n = t > 0.5f ? b : a;
                return cap(n.name) + " (" + n.key + ")";
            }
            int pb = Math.round(t * 100);
            if (pb <= 5) return cap(a.name) + " (" + a.key + ")";
            if (pb >= 95) return cap(b.name) + " (" + b.key + ")";
            return cap(a.name) + " " + (100 - pb) + "% + " + b.name + " " + pb + "%";
        }
        int[] split = splitNotes();
        int band = bandAt(split, cc4);
        boolean closed = band == BAND_CLOSED;
        int key = keyFor(split, band);
        if (band == BAND_HALF) return "Half open (" + key + ")";
        int[] z = NativeEngine.kitPedalZones(key);
        String name = closed ? "Closed" : split != null ? "Open" : "Hi-hat";
        for (int p : z) {
            int lo = p >> 8, hi = p & 0xFF;
            if (cc4 >= lo && cc4 <= hi) {
                name = zoneName(lo, hi, closed);
                break;
            }
        }
        return name + " (" + key + ")";
    }

    private static String zoneName(int lo, int hi, boolean closedSide) {
        if (closedSide) return "Closed";
        float mid = (lo + hi) / 2f / 127f;
        if (mid < 0.3f) return "Open";
        if (mid < 0.6f) return "Half open";
        if (mid < 0.85f) return "Loose";
        return "Closed";
    }

    private void updateZones() {
        lastZonesKey = zonesKey();
        int[] split = splitNotes();
        List<Opening> o = openings();
        if (!o.isEmpty()) {
            List<HiHatPedalView.Zone> bands = new ArrayList<>();
            for (int i = 0; i < o.size(); i++) {
                int lo = bandStart(o, i), hi = i + 1 < o.size() ? bandStart(o, i + 1) - 1 : 127;
                if (hi < lo) continue;
                bands.add(new HiHatPedalView.Zone(lo, hi, cap(o.get(i).name),
                        0.1f + 0.9f * i / Math.max(1, o.size() - 1)));
            }
            graph.setZones(bands, s.closedFrom, true);
            return;
        }
        List<HiHatPedalView.Zone> out = new ArrayList<>();
        String curLabel = null;
        int curKey = -1, curStart = 0, curZone = -2;
        for (int v = 0; v <= 128; v++) {
            int key = -1, zone = -1;
            String label = null;
            if (v <= 127) {
                int band = bandAt(split, v);
                boolean closed = band == BAND_CLOSED;
                key = keyFor(split, band);
                int[] z = band == BAND_HALF ? new int[0] : NativeEngine.kitPedalZones(key);
                if (band == BAND_HALF) label = "Half open";
                for (int i = 0; i < z.length; i++) {
                    int lo = z[i] >> 8, hi = z[i] & 0xFF;
                    if (v >= lo && v <= hi) {
                        zone = i;
                        label = zoneName(lo, hi, closed);
                        break;
                    }
                }
                if (label == null) label = closed ? "Closed" : split != null ? "Open" : "Hi-hat";
            }
            if (v == 128 || key != curKey || zone != curZone) {
                if (curLabel != null) {
                    int end = v - 1;
                    float shade = curLabel.equals("Closed") ? 1f
                            : curLabel.equals("Hi-hat") ? 0.15f : (curStart + end) / 2f / 127f * 0.8f;
                    out.add(new HiHatPedalView.Zone(curStart, end, curLabel, shade));
                }
                curKey = key;
                curZone = zone;
                curStart = v;
                curLabel = label;
            }
        }
        graph.setZones(out, s.closedFrom, split != null);
    }

    // ------------------------------------------------------------------ calibration

    /** The CC currently treated as the pedal: the calibrated one, else the mapped one. */
    private int currentPedalCc() {
        if (step == STEP_OPEN || step == STEP_CLOSED_STOP || step == STEP_CLOSED_POINT) return detectedCc;
        return s.calibrated() ? s.cc : host.mappedPedalCc();
    }

    private void startCalibration() {
        for (int i = 0; i < 128; i++) {
            ccMin[i] = Integer.MAX_VALUE;
            ccMax[i] = -1;
        }
        detectedCc = -1;
        footOffRaw = -1;
        stepError = null;
        stepHits = 0;
        step = STEP_PUMP;
        trackAllCcs();
        refresh();
    }

    private void trackAllCcs() {
        for (int cc = 0; cc < 128; cc++) {
            int v = NativeEngine.ccValue(cc);
            if (v < 0) continue;
            ccMin[cc] = Math.min(ccMin[cc], v);
            ccMax[cc] = Math.max(ccMax[cc], v);
        }
        int best = -1, bestRange = 0;
        for (int cc = 0; cc < 128; cc++) {
            int r = ccMax[cc] - (ccMin[cc] == Integer.MAX_VALUE ? ccMax[cc] : ccMin[cc]);
            if (r > bestRange) {
                bestRange = r;
                best = cc;
            }
        }
        detectedCc = bestRange >= 16 ? best : -1;
    }

    private void nextStep() {
        stepError = null;
        if (step == STEP_PUMP) {
            if (detectedCc < 0) {
                stepError = "No pedal movement seen yet. Move it fully open and fully closed.";
                refresh();
                return;
            }
            step = STEP_OPEN;
            stepHits = 0;
        } else if (step == STEP_OPEN) {
            if (stepHits == 0) {
                stepError = "Hit the hi-hat once with your foot off first: the module only sends the pedal "
                        + "position with a hit.";
                refresh();
                return;
            }
            footOffRaw = NativeEngine.ccValue(detectedCc);
            if (footOffRaw < 0) {
                stepError = "Nothing read from CC" + detectedCc + " yet. Move the pedal, then take your foot off.";
                refresh();
                return;
            }
            step = STEP_CLOSED_STOP;
            stepHits = 0;
        } else if (step == STEP_CLOSED_STOP) {
            if (stepHits == 0) {
                stepError = "Hit the hi-hat once with the pedal held all the way down first.";
                refresh();
                return;
            }
            // Both stops are read with the pedal held still, so the direction comes from
            // the player's own two positions, not from the range seen while rocking it
            // (the screen samples the CC a few times a second and can miss the ends).
            int closed = NativeEngine.ccValue(detectedCc);
            if (Math.abs(closed - footOffRaw) < 16) {
                stepError = "That reads " + closed + ", almost the same as foot off (" + footOffRaw
                        + "). Hold the pedal all the way down, hit the hi-hat, then tap Next.";
                refresh();
                return;
            }
            s.cc = detectedCc;
            s.openRaw = footOffRaw;
            s.closedRaw = closed;
            if (s.closedFrom < MIN_CLOSED_FROM) s.closedFrom = HiHatSettings.DEFAULT_CLOSED_FROM;
            changed(true);
            step = STEP_CLOSED_POINT;
            stepHits = 0;
        } else if (step == STEP_CLOSED_POINT) {
            if (stepHits == 0) {
                stepError = "Hit the hi-hat once with the cymbals just meeting first. Or tap Skip.";
                refresh();
                return;
            }
            int raw = NativeEngine.ccValue(s.cc);
            int at = s.map(raw);
            // A reading at (or next to) the open stop means the foot wasn't down yet: taking
            // it would make every hit but a fully open one play closed.
            if (at < MIN_CLOSED_FROM) {
                stepError = "The pedal still reads as open (" + percentClosed(at) + "% closed). Press down until "
                        + "the cymbals meet, hold, then tap Next. Or tap Skip.";
                refresh();
                return;
            }
            s.closedFrom = at;
            changed(true);
            finishCalibration();
            return;
        }
        refresh();
    }

    /**
     * Swaps the OPEN and CLOSED stops. For a calibration taken with the foot
     * still on the pedal at step 2 (xD3, 2026-12-19: CC1 is 0 open and 111
     * closed, but it was saved the other way round).
     */
    private void flipDirection() {
        if (!s.calibrated()) return;
        cancelCalibration();
        int o = s.openRaw;
        s.openRaw = s.closedRaw;
        s.closedRaw = o;
        if (s.closedFrom < MIN_CLOSED_FROM) s.closedFrom = HiHatSettings.DEFAULT_CLOSED_FROM;
        changed(true);
        host.status("Flipped: open at " + s.openRaw + ", closed at " + s.closedRaw);
    }

    private void skipStep() {
        stepError = null;
        if (step == STEP_CLOSED_POINT) finishCalibration();
    }

    private void finishCalibration() {
        step = STEP_IDLE;
        seenLo = seenHi = -1;
        host.status("Hi-hat pedal calibrated: CC" + s.cc + ", open " + s.openRaw + ", closed " + s.closedRaw
                + ", closed from CC4 " + s.closedFrom);
        refresh();
    }

    private void cancelCalibration() {
        stepError = null;
        step = STEP_IDLE;
        refresh();
    }

    /** Dragging a stop before calibrating starts from the mapped pedal's own range. */
    private void ensureCalibratedForDrag() {
        if (s.calibrated()) return;
        s.cc = host.mappedPedalCc();
        boolean inv = host.mappedPedalInverted();
        if (s.openRaw == s.closedRaw || !inv && s.openRaw > s.closedRaw || inv && s.openRaw < s.closedRaw) {
            s.openRaw = inv ? 127 : 0;
            s.closedRaw = inv ? 0 : 127;
        }
    }

    private void showStep() {
        switch (step) {
            case STEP_PUMP:
                stepPrompt.setText("1 of 4: Rock the pedal");
                stepSub.setText("Hit the hi-hat a few times at different pedal positions, from fully open to fully closed. "
                        + (detectedCc >= 0 ? "Found CC" + detectedCc + ". Tap Next." : "Nothing seen yet."));
                break;
            case STEP_OPEN:
                stepPrompt.setText("2 of 4: Foot off");
                stepSub.setText("Take your foot right off the pedal, hit the hi-hat once, then tap Next. Now: CC"
                        + detectedCc + " = " + NativeEngine.ccValue(detectedCc) + ".");
                break;
            case STEP_CLOSED_STOP:
                stepPrompt.setText("3 of 4: Fully closed");
                stepSub.setText("Hold the pedal all the way down, hit the hi-hat once, then tap Next. Foot off read "
                        + footOffRaw + ". Now: CC" + detectedCc + " = " + NativeEngine.ccValue(detectedCc) + ".");
                break;
            case STEP_CLOSED_POINT:
                stepPrompt.setText("4 of 4: Where does it close?");
                stepSub.setText("Press down until the cymbals just meet, hold, hit the hi-hat once, then tap Next. Skip keeps CC4 "
                        + s.closedFrom + ". Now: "
                        + percentClosed(s.map(Math.max(0, NativeEngine.ccValue(s.cc)))) + "% closed.");
                break;
            default:
                break;
        }
        if (stepError != null) stepSub.setText(stepError + "\n\n" + stepSub.getText());
    }

    // ------------------------------------------------------------------ state

    private void changed(boolean save) {
        host.apply();
        if (save) s.save();
        lastZonesKey = "";
        refresh();
    }

    private void refresh() {
        if (graph == null) return;
        updating = true;
        boolean cal = step != STEP_IDLE;
        startButton.setVisibility(cal ? View.GONE : View.VISIBLE);
        nextButton.setEnabled(cal);
        skipButton.setEnabled(step == STEP_CLOSED_POINT);
        cancelButton.setEnabled(cal);
        ((View) nextButton.getParent()).setVisibility(cal ? View.VISIBLE : View.GONE);
        if (cal) {
            showStep();
        } else {
            stepPrompt.setText(s.calibrated() ? "Calibrated" : "Not calibrated");
            stepSub.setText(s.calibrated() ? "Run again any time, or drag the stops above."
                    : "Rock the pedal, take your foot off, show where it closes.");
        }
        curveSpinner.setSelection(s.curve);
        curveSpinner.setEnabled(s.calibrated());
        flipButton.setEnabled(s.calibrated() && step == STEP_IDLE);
        splashBox.setChecked(s.splashOn);
        blendBox.setChecked(s.blend);
        synthSection.setVisibility(host.synthHatAvailable() ? View.VISIBLE : View.GONE);
        synthBox.setChecked(host.synthHatOn());
        splashBar.setProgress(s.splashMs - 50);
        splashMsText.setText(s.splashMs + " ms");
        splashBar.setEnabled(s.splashOn);

        int pedalCc = currentPedalCc();
        String label = pedalCc >= 0 ? "PEDAL CC" + pedalCc : "PEDAL";
        if (s.calibrated() && step == STEP_IDLE) {
            graph.setCalibration(label, s.openRaw, s.closedRaw, s, true);
        } else {
            boolean inv = host.mappedPedalInverted();
            graph.setCalibration(label, inv ? 127 : 0, inv ? 0 : 127, LINEAR, step == STEP_IDLE);
        }
        calText.setText(s.calibrated()
                ? "Pedal CC" + s.cc + ": open at " + s.openRaw + ", closed at " + s.closedRaw + ", "
                        + HiHatSettings.CURVE_NAMES[s.curve].toLowerCase() + ".\nHi-hat plays closed from CC4 "
                        + s.closedFrom + " (" + percentClosed(s.closedFrom) + "% of the travel)."
                : "Using the pad mapping's pedal: CC" + host.mappedPedalCc()
                        + (host.mappedPedalInverted() ? " (inverted)" : "") + " passed straight through.\n"
                        + "Hi-hat plays closed from CC4 " + s.closedFrom + ".");
        showFoot(0);
        updateZones();
        updating = false;
    }

    /** A plain linear calibration, for drawing the pedal before it is calibrated. */
    private static final HiHatSettings LINEAR = new HiHatSettings(null);
}
