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

        /** Push the settings to the engine (the splash note depends on the kit). */
        void apply();

        void status(String message);
    }

    private static final int MAX_DOTS = 24;
    private static final int STEP_IDLE = 0, STEP_PUMP = 1, STEP_OPEN = 2, STEP_CLOSED_POINT = 3;

    private final Context ctx;
    private final Host host;
    private final HiHatSettings s;

    private HiHatPedalView graph;
    private TextView nowText, nowSub, stepPrompt, stepSub, calText, footText, splashText;
    private Button startButton, nextButton, skipButton, cancelButton, resetButton;
    private Spinner curveSpinner;
    private CheckBox splashBox;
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
        col.addView(Skin.hint(ctx, "Shows where the app thinks your hi-hat is open and closed as you move the pedal, "
                + "and lets you line that up with what your foot feels. Move the pedal and watch the red needle."));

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
        live.addView(Skin.hint(ctx, "Top bar: drag OPEN and CLOSED to where your pedal really stops. Bottom bar: drag "
                + "the CLOSED FROM marker to where a hit should start sounding closed; the dashed line on the top bar "
                + "shows that point on your pedal. Dots are your recent hi-hat hits, orange when they played closed."));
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
        cal.addView(Skin.hint(ctx, "Stays open longer keeps the first part of the travel open and closes near the "
                + "bottom; Closes sooner does the opposite. The curve only applies once the pedal is calibrated."));
        calText = Skin.readout(ctx);
        cal.addView(calText);
        resetButton = Skin.outline(Skin.button(ctx, "Reset hi-hat pedal settings", v -> {
            cancelCalibration();
            s.reset();
            changed(true);
            host.status("Hi-hat pedal settings reset");
        }));
        cal.addView(resetButton);
        col.addView(section("Calibrate", cal));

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
        foot.addView(Skin.hint(ctx, "The chick (closing the pedal with your foot) is the module's foot note, usually 44; "
                + "set how loud it plays in Velocity check. A splash is the pedal snapping shut and straight back open. "
                + "Turn on app splashes only if your module doesn't send a note for them: the list above shows every "
                + "foot note that arrives, so try a few splashes first. App splashes play the kit's open hi-hat, "
                + "louder the faster you snap the pedal open within the window."));
        col.addView(section("Foot chick and splash", foot));

        col.addView(section("About your module", Skin.hint(ctx, "ATV doesn't publish which CC the xD3 sends for the "
                + "aD-H14 pedal, or which way round. The calibration finds out: it works with any CC, either "
                + "direction. The xD3 has its own HH Closed Adjust (where it treats the hi-hat as closed) and "
                + "Pedal HH Sens (chick and splash volume); if the needle never reaches the closed end, try raising "
                + "HH Closed Adjust on the module before recalibrating here. Roland modules send the pedal on a "
                + "selectable CC (CC4 by default on the TD-30); the Alesis Nitro Ultimate XL sends it as aftertouch, "
                + "which this page can't read yet.")));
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

    private String zonesKey() {
        int[] split = splitNotes();
        int openKey = host.kitNote(split != null ? split[0] : 46);
        int closedKey = split != null ? host.kitNote(split[1]) : -1;
        return openKey + "/" + closedKey + "/" + s.closedFrom + "/" + java.util.Arrays.toString(NativeEngine.kitPedalZones(openKey))
                + java.util.Arrays.toString(closedKey >= 0 ? NativeEngine.kitPedalZones(closedKey) : new int[0]);
    }

    /** What plays at this CC4: the zone name and kit note. */
    private String soundAt(int cc4) {
        int[] split = splitNotes();
        boolean closed = split != null && cc4 >= s.closedFrom;
        int key = host.kitNote(split == null ? 46 : closed ? split[1] : split[0]);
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
        List<HiHatPedalView.Zone> out = new ArrayList<>();
        String curLabel = null;
        int curKey = -1, curStart = 0, curZone = -2;
        for (int v = 0; v <= 128; v++) {
            int key = -1, zone = -1;
            String label = null;
            if (v <= 127) {
                boolean closed = split != null && v >= s.closedFrom;
                key = host.kitNote(split == null ? 46 : closed ? split[1] : split[0]);
                int[] z = NativeEngine.kitPedalZones(key);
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
        if (step == STEP_OPEN || step == STEP_CLOSED_POINT) return detectedCc;
        return s.calibrated() ? s.cc : host.mappedPedalCc();
    }

    private void startCalibration() {
        for (int i = 0; i < 128; i++) {
            ccMin[i] = Integer.MAX_VALUE;
            ccMax[i] = -1;
        }
        detectedCc = -1;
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
        if (step == STEP_PUMP) {
            if (detectedCc < 0) {
                host.status("No pedal movement seen yet: move it all the way open and closed");
                return;
            }
            step = STEP_OPEN;
        } else if (step == STEP_OPEN) {
            int open = NativeEngine.ccValue(detectedCc);
            int lo = ccMin[detectedCc], hi = ccMax[detectedCc];
            // The closed stop is whichever end of the travel is further from where the foot-off pedal rests.
            int closed = Math.abs(open - lo) > Math.abs(open - hi) ? lo : hi;
            if (open == closed) {
                host.status("Open and closed came out the same: take your foot fully off and try again");
                return;
            }
            s.cc = detectedCc;
            s.openRaw = open;
            s.closedRaw = closed;
            changed(true);
            step = STEP_CLOSED_POINT;
        } else if (step == STEP_CLOSED_POINT) {
            int raw = NativeEngine.ccValue(s.cc);
            s.closedFrom = Math.max(1, s.map(raw));
            changed(true);
            finishCalibration();
            return;
        }
        refresh();
    }

    private void skipStep() {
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
                stepPrompt.setText("1 of 3: Rock the pedal");
                stepSub.setText("Move the pedal all the way from fully open to fully closed a few times. "
                        + (detectedCc >= 0 ? "Found CC" + detectedCc + ", " + ccMin[detectedCc] + " to "
                                + ccMax[detectedCc] + ". Tap Next when it stops growing." : "Nothing seen yet."));
                break;
            case STEP_OPEN:
                stepPrompt.setText("2 of 3: Foot off");
                stepSub.setText("Take your foot right off so the hi-hat is fully open, then tap Next. Now: CC"
                        + detectedCc + " = " + NativeEngine.ccValue(detectedCc) + ".");
                break;
            case STEP_CLOSED_POINT:
                stepPrompt.setText("3 of 3: Where does it close?");
                stepSub.setText("Press down until the cymbals just meet, the point you'd call closed, hold it there "
                        + "and tap Next. Or Skip to keep closed from CC4 " + s.closedFrom + ". Now: "
                        + percentClosed(s.map(Math.max(0, NativeEngine.ccValue(s.cc)))) + "% closed.");
                break;
            default:
                break;
        }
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
            stepSub.setText(s.calibrated() ? "Run it again any time, or drag the stops on the graphic."
                    : "Three steps: rock the pedal, take your foot off, then show where it closes.");
        }
        curveSpinner.setSelection(s.curve);
        curveSpinner.setEnabled(s.calibrated());
        splashBox.setChecked(s.splashOn);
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
