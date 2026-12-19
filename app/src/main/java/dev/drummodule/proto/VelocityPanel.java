package dev.drummodule.proto;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Setup > Velocity: a guided soft-to-hard check per pad, a graph of what the
 * module sends against the kit's ideal range, an assessment with advice for
 * the module, and in-app velocity scaling (all pads or per pad) as the fix.
 */
final class VelocityPanel {
    interface Host {
        /** The kit note a module note plays with the current pad mapping. */
        int kitNoteFor(int padNote);

        /** The key the loaded SFZ file plays for a module note (where its velocity layers are). */
        default int sfzKeyFor(int padNote) {
            return kitNoteFor(padNote);
        }

        void status(String message);
    }

    private final Context ctx;
    private final Host host;
    private final VelocitySettings settings;

    /** Runs per pad (module note), in the order first tested. */
    private final Map<Integer, List<Integer>> takes = new LinkedHashMap<>();
    private long since = -1;
    private int pad = -1;
    private boolean takeOpen;
    /** The run closed itself at MAX_HITS; more hits on that pad are left out, not a new run. */
    private boolean takeFull;
    private int ignored;
    private VelocityCheck.Result result;

    private TextView prompt, sub, headline, findings, moduleAdvice, appAdvice, idealText, summary, editing;
    private VelocityGraphView graph;
    private Button suggestButton;
    private CheckBox ownBox;
    private final List<Slider> sliders = new ArrayList<>();
    private boolean updatingControls;

    VelocityPanel(Context ctx, Host host, VelocitySettings settings) {
        this.ctx = ctx;
        this.host = host;
        this.settings = settings;
    }

    // ------------------------------------------------------------------ view

    void buildPage(LinearLayout col) {
        col.addView(Skin.hint(ctx, "Hit one pad about " + VelocityCheck.TARGET_HITS + " times, softest to hardest, "
                + "then tap Next pad. Compares what your module sends with what the kit expects."));

        LinearLayout check = Skin.card(ctx);
        prompt = Skin.heading(ctx, "", 20);
        check.addView(prompt);
        sub = Skin.hint(ctx, "");
        check.addView(sub);
        graph = new VelocityGraphView(ctx);
        check.addView(graph, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Skin.dp(230)));
        idealText = Skin.hint(ctx, "");
        check.addView(idealText);
        LinearLayout row = Skin.row(ctx, 8);
        Button next = Skin.primary(Skin.button(ctx, "Next pad", v -> nextPad()));
        Button redo = Skin.button(ctx, "Redo pad", v -> redoPad());
        Button clear = Skin.outline(Skin.button(ctx, "Clear all", v -> clearAll()));
        for (Button b : new Button[] { next, redo, clear })
            row.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        check.addView(row);
        col.addView(section("Soft-to-hard check", check));

        LinearLayout verdict = Skin.card(ctx);
        headline = Skin.heading(ctx, "", 16);
        verdict.addView(headline);
        findings = Skin.body(ctx, "");
        verdict.addView(findings);
        moduleAdvice = Skin.body(ctx, "");
        verdict.addView(moduleAdvice);
        appAdvice = Skin.body(ctx, "");
        verdict.addView(appAdvice);
        suggestButton = Skin.primary(Skin.button(ctx, "Use suggested scaling for this pad", v -> applySuggestion()));
        verdict.addView(suggestButton);
        col.addView(section("Assessment", verdict));

        LinearLayout scale = Skin.card(ctx);
        editing = Skin.text(ctx, "", 14, Skin.semi, Skin.INK);
        scale.addView(editing);
        ownBox = new CheckBox(ctx);
        ownBox.setText("Separate scaling for this pad");
        ownBox.setOnCheckedChangeListener((b, on) -> {
            if (updatingControls || pad < 0) return;
            settings.setOwn(pad, on);
            changed(true);
        });
        Skin.styleTree(ownBox);
        scale.addView(ownBox);
        addSlider(scale, new Slider("Soft in", 1, 126, "Module velocity at or below this plays as the softest") {
            int get(VelocityCheck.Curve c) { return c.inLo; }
            void set(VelocityCheck.Curve c, int v) { c.inLo = v; if (c.inHi <= v) c.inHi = v + 1; }
        });
        addSlider(scale, new Slider("Hard in", 2, 127, "Module velocity at or above this plays at full 127") {
            int get(VelocityCheck.Curve c) { return c.inHi; }
            void set(VelocityCheck.Curve c, int v) { c.inHi = v; if (c.inLo >= v) c.inLo = v - 1; }
        });
        addSlider(scale, new Slider("Softest", 1, 64, "Lowest velocity the kit gets") {
            int get(VelocityCheck.Curve c) { return c.floor; }
            void set(VelocityCheck.Curve c, int v) { c.floor = v; }
        });
        addSlider(scale, new Slider("Curve", -100, 100, "Left lifts soft hits, right holds them back") {
            int get(VelocityCheck.Curve c) { return c.shape; }
            void set(VelocityCheck.Curve c, int v) { c.shape = v; }
            @Override
            String text(int v) { return v == 0 ? "linear" : (v > 0 ? "+" : "") + v; }
        });
        LinearLayout resetRow = Skin.row(ctx, 8);
        Button reset = Skin.button(ctx, "Reset", v -> {
            VelocityCheck.Curve c = target();
            VelocityCheck.Curve d = new VelocityCheck.Curve();
            c.inLo = d.inLo;
            c.inHi = d.inHi;
            c.floor = d.floor;
            c.shape = d.shape;
            changed(true);
        });
        Button resetAll = Skin.outline(Skin.button(ctx, "Reset all pads", v -> {
            settings.resetAll();
            changed(true);
            host.status("Velocity scaling reset for all pads");
        }));
        resetRow.addView(reset, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        resetRow.addView(resetAll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        scale.addView(resetRow);
        scale.addView(Skin.hint(ctx, "Scaling can't separate hits that all arrive at 127. If the module maxes out, "
                + "lower its sensitivity first."));
        col.addView(section("App scaling", scale));

        summary = Skin.readout(ctx);
        col.addView(section("Pads checked", summary));
        refresh();
    }

    private LinearLayout section(String label, View... views) {
        LinearLayout l = Skin.column(ctx, 6);
        l.addView(Skin.label(ctx, label));
        for (View v : views) l.addView(v);
        return l;
    }

    // ------------------------------------------------------------------ hits

    /** Call when the page is shown: only hits from now on count. */
    void onShown() {
        since = NativeEngine.hitsSince(Long.MAX_VALUE)[0];
        refresh();
    }

    /** Poll for new hits (UI thread, while the page is visible). */
    void tick() {
        if (since < 0) return;
        long[] h = NativeEngine.hitsSince(since);
        since = h[0];
        if (h.length <= 1) return;
        for (int i = 1; i < h.length; i++) {
            int note = (int) (h[i] >> 16) & 0x7F;
            int raw = (int) (h[i] >> 8) & 0x7F;
            if (takeFull && note == pad) continue;
            if (pad < 0 || !takeOpen) {
                pad = note;
                takeFull = false;
                takes.remove(pad); // a new run replaces the old one and moves to the end
                takes.put(pad, new ArrayList<>());
                takeOpen = true;
                ignored = 0;
            }
            if (note == pad) {
                List<Integer> t = takes.get(pad);
                t.add(raw);
                if (t.size() >= VelocityCheck.MAX_HITS) {
                    takeOpen = false;
                    takeFull = true;
                }
            } else {
                ignored++;
            }
        }
        refresh();
    }

    private void nextPad() {
        takeOpen = false;
        takeFull = false;
        refresh();
    }

    private void redoPad() {
        if (pad < 0) return;
        takes.put(pad, new ArrayList<>());
        takeOpen = true;
        takeFull = false;
        ignored = 0;
        refresh();
    }

    private void clearAll() {
        takes.clear();
        pad = -1;
        takeOpen = false;
        takeFull = false;
        ignored = 0;
        refresh();
    }

    // ------------------------------------------------------------------ scaling

    /** The curve the sliders edit: this pad's own, or the one for all pads. */
    private VelocityCheck.Curve target() {
        return pad >= 0 && settings.hasOwn(pad) ? settings.forPad(pad) : settings.global;
    }

    private void applySuggestion() {
        if (pad < 0 || result == null || result.suggestion == null) return;
        settings.setOwn(pad, true);
        VelocityCheck.Curve c = settings.forPad(pad);
        VelocityCheck.Curve s = result.suggestion;
        c.inLo = s.inLo;
        c.inHi = s.inHi;
        c.floor = s.floor;
        c.shape = s.shape;
        changed(true);
        host.status(padName(pad) + ": " + c.describe());
    }

    private void changed(boolean save) {
        target().sanitise();
        settings.apply();
        if (save) settings.save();
        refresh();
    }

    // ------------------------------------------------------------------ display

    private String padName(int padNote) {
        int kit = host.kitNoteFor(padNote);
        PadStageView.Pad p = PadStageView.padForKitNote(kit);
        return (p != null ? p.name : GmDrums.label(kit)) + " (note " + padNote + ")";
    }

    private VelocityCheck.Ideal idealFor(int padNote) {
        if (padNote < 0) return VelocityCheck.idealFor(null);
        return VelocityCheck.idealFor(NativeEngine.kitVelocityLayers(host.sfzKeyFor(padNote)));
    }

    private static int[] toArray(List<Integer> l) {
        int[] a = new int[l == null ? 0 : l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }

    private void refresh() {
        if (prompt == null) return;
        int[] raw = toArray(pad >= 0 ? takes.get(pad) : null);
        VelocityCheck.Curve curve = pad >= 0 ? settings.forPad(pad) : settings.global;
        int[] played = new int[raw.length];
        for (int i = 0; i < raw.length; i++) played[i] = curve.map(raw[i]);
        VelocityCheck.Ideal ideal = idealFor(pad);
        graph.setData(raw, played, ideal);
        idealText.setText(pad >= 0 ? "Ideal for " + padName(pad) + ": " + ideal.describe() + "." : ideal.describe() + ".");

        if (pad < 0) {
            prompt.setText("Hit any pad to start");
            sub.setText("Softest first, a little harder each hit, ending with your hardest.");
        } else if (takeOpen) {
            prompt.setText(padName(pad));
            String s = raw.length + " of about " + VelocityCheck.TARGET_HITS + " hits. "
                    + (raw.length < VelocityCheck.TARGET_HITS ? "Keep going, a little harder each time."
                            : "Tap Next pad when you've played your hardest.");
            if (ignored > 0) s += " " + ignored + (ignored == 1 ? " hit" : " hits") + " on other pads ignored "
                    + "(crosstalk, if you didn't hit them).";
            sub.setText(s);
        } else if (takeFull) {
            prompt.setText(padName(pad) + ": done");
            sub.setText(VelocityCheck.MAX_HITS + " hits is the most a check keeps, so more hits on this pad are "
                    + "left out. Hit the next pad to check it, or Redo pad.");
        } else {
            prompt.setText(padName(pad) + ": done");
            sub.setText("Hit the next pad to check it, or Redo pad.");
        }

        result = VelocityCheck.assess(raw, curve, ideal);
        headline.setText(result.headline);
        boolean assessed = result.verdict != VelocityCheck.Verdict.NOT_ENOUGH;
        headline.setTextColor(result.verdict == VelocityCheck.Verdict.GOOD ? Skin.INK
                : assessed ? Skin.SIGNAL : Skin.MUTED);
        StringBuilder f = new StringBuilder();
        if (assessed) {
            f.append("Module sent ").append(result.rawMin).append(" to ").append(result.rawMax);
            if (!curve.isIdentity()) f.append(", the kit got ").append(result.playedMin).append(" to ").append(result.playedMax);
            f.append(".");
            for (String s : result.findings) f.append("\n• ").append(s);
        }
        findings.setText(f);
        findings.setVisibility(assessed ? View.VISIBLE : View.GONE);
        moduleAdvice.setText(result.moduleAdvice);
        moduleAdvice.setVisibility(assessed ? View.VISIBLE : View.GONE);
        appAdvice.setText(result.appAdvice);
        appAdvice.setVisibility(assessed ? View.VISIBLE : View.GONE);
        suggestButton.setVisibility(assessed && result.suggestion != null ? View.VISIBLE : View.GONE);

        // Scaling controls.
        updatingControls = true;
        ownBox.setEnabled(pad >= 0);
        ownBox.setChecked(pad >= 0 && settings.hasOwn(pad));
        ownBox.setText(pad >= 0 ? "Separate scaling for " + padName(pad) : "Separate scaling for this pad (hit a pad first)");
        VelocityCheck.Curve t = target();
        editing.setText((t == settings.global ? "Editing: all pads" : "Editing: " + padName(pad) + " only")
                + "\n" + t.describe());
        for (Slider s : sliders) s.show(t);
        updatingControls = false;

        // Summary.
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, List<Integer>> e : takes.entrySet()) {
            int[] r = toArray(e.getValue());
            if (r.length == 0) continue;
            VelocityCheck.Curve c = settings.forPad(e.getKey());
            VelocityCheck.Result res = VelocityCheck.assess(r, c, idealFor(e.getKey()));
            if (sb.length() > 0) sb.append('\n');
            sb.append(padName(e.getKey())).append(": ").append(VelocityCheck.min(r)).append("-")
                    .append(VelocityCheck.max(r)).append(", ").append(r.length).append(" hits, ")
                    .append(res.verdict == VelocityCheck.Verdict.NOT_ENOUGH ? "not enough hits"
                            : res.verdict.name().toLowerCase(java.util.Locale.ROOT).replace('_', ' '));
            if (settings.hasOwn(e.getKey())) sb.append(" (own scaling)");
        }
        summary.setText(sb.length() == 0 ? "None yet" : sb);
    }

    // ------------------------------------------------------------------ sliders

    private abstract class Slider {
        final String label, help;
        final int min, max;
        SeekBar bar;
        TextView value;

        Slider(String label, int min, int max, String help) {
            this.label = label;
            this.min = min;
            this.max = max;
            this.help = help;
        }

        abstract int get(VelocityCheck.Curve c);

        abstract void set(VelocityCheck.Curve c, int v);

        String text(int v) {
            return String.valueOf(v);
        }

        void show(VelocityCheck.Curve c) {
            int v = get(c);
            bar.setProgress(v - min);
            value.setText(text(v));
        }
    }

    private void addSlider(LinearLayout parent, Slider s) {
        LinearLayout block = Skin.column(ctx, 0);
        LinearLayout row = Skin.row(ctx, 8);
        row.addView(Skin.text(ctx, s.label, 13, Skin.regular, Skin.BODY2),
                new LinearLayout.LayoutParams(Skin.dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        s.bar = new SeekBar(ctx);
        s.bar.setContentDescription(s.label);
        s.bar.setMax(s.max - s.min);
        Skin.seekBar(s.bar);
        s.value = Skin.text(ctx, "", 12, Skin.mono, Skin.INK);
        s.value.setGravity(Gravity.END);
        s.bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar b, int p, boolean fromUser) {
                if (!fromUser || updatingControls) return;
                s.set(target(), s.min + p);
                changed(false);
            }

            @Override
            public void onStartTrackingTouch(SeekBar b) {}

            @Override
            public void onStopTrackingTouch(SeekBar b) {
                settings.save();
            }
        });
        row.addView(s.bar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(s.value, new LinearLayout.LayoutParams(Skin.dp(52), ViewGroup.LayoutParams.WRAP_CONTENT));
        block.addView(row);
        block.addView(Skin.hint(ctx, s.help));
        sliders.add(s);
        parent.addView(block);
    }
}
