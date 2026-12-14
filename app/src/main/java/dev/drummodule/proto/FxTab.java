package dev.drummodule.proto;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The FX tab from the mockup (compressor with gain reduction meter, reverb
 * with type, size, decay, mix and per-group sends) and the Play tab's master
 * volume row. Settings live in FxSettings, saved per kit.
 */
final class FxTab {
    private static final int CHIP_EDGE = 0xFF8E9299;
    private static final int SWITCH_OFF = 0xFFB9BBBF;

    private final Context ctx;
    private final FxSettings fx;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private Switch compSwitch, revSwitch;
    private LinearLayout compControls, revControls;
    private GrMeter grMeter;
    private TextView grText, kitNote;
    private final List<Slider> sliders = new ArrayList<>();
    private final List<Button> typeChips = new ArrayList<>();
    private final List<Button> sourceChips = new ArrayList<>();
    private LinearLayout algoControls, irControls;
    private TextView irName, irStatus, irCredit;
    private IrStorePanel irStore;
    private final List<Button> presetChips = new ArrayList<>();
    private Switch limSwitch;
    private TextView limText;
    private MixerSettings mixer;
    private Runnable mixerChanged;
    private SeekBar masterBar;
    private TextView masterValue;

    private boolean visible;
    private int statusTicks;
    private float limShown;
    private float grShown;

    FxTab(Context ctx, FxSettings fx) {
        this.ctx = ctx;
        this.fx = fx;
    }

    // ------------------------------------------------------------------ FX tab

    /** The kit mixer, whose per-pad compressors the presets set; `changed` refreshes the mixer page. */
    void setMixer(MixerSettings m, Runnable changed) {
        mixer = m;
        mixerChanged = changed;
    }

    /** Fills a page column with the FX tab. */
    void buildPage(LinearLayout col) {
        // Compressor
        LinearLayout comp = card();
        compSwitch = toggle("Compressor on or off");
        comp.addView(header("Compressor", compSwitch));
        compControls = Skin.column(ctx, 6);
        android.widget.HorizontalScrollView presetScroll = new android.widget.HorizontalScrollView(ctx);
        presetScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout presets = Skin.row(ctx, 6);
        for (int i = 0; i < CompPresets.NAMES.length; i++) {
            final int idx = i;
            Button b = chip(CompPresets.NAMES[i]);
            b.setOnClickListener(v -> applyPreset(idx));
            presetChips.add(b);
            presets.addView(b);
        }
        presetScroll.addView(presets);
        comp.addView(presetScroll);
        TextView presetHint = Skin.hint(ctx, "Presets set the bus and per-pad compressors from how loud you've just "
                + "played, so play a few hits first.");
        comp.addView(presetHint);
        LinearLayout gr = Skin.row(ctx, 8);
        gr.addView(Skin.text(ctx, "Gain reduction", 12, Skin.regular, Skin.MUTED),
                new LinearLayout.LayoutParams(Skin.dp(96), ViewGroup.LayoutParams.WRAP_CONTENT));
        grMeter = new GrMeter(ctx);
        grMeter.setContentDescription("Gain reduction");
        gr.addView(grMeter, new LinearLayout.LayoutParams(0, Skin.dp(6), 1));
        grText = Skin.text(ctx, "", 12, Skin.regular, Skin.INK);
        grText.setGravity(Gravity.END);
        gr.addView(grText, new LinearLayout.LayoutParams(Skin.dp(56), ViewGroup.LayoutParams.WRAP_CONTENT));
        compControls.addView(gr);
        addSlider(compControls, new Slider("Threshold", -40, 0, 1) {
            float get() { return fx.threshold; }
            void set(float v) { fx.preset = null; fx.threshold = v; fx.applyCompressor(); }
            String text(float v) { return fmt(v) + " dB"; }
        });
        addSlider(compControls, new Slider("Ratio", 1, 20, 0.5f) {
            float get() { return fx.ratio; }
            void set(float v) { fx.preset = null; fx.ratio = v; fx.applyCompressor(); }
            String text(float v) { return fmt(v) + ":1"; }
        });
        addSlider(compControls, new Slider("Attack", 0.1f, 50, 0.1f) {
            float get() { return fx.attack; }
            void set(float v) { fx.preset = null; fx.attack = v; fx.applyCompressor(); }
            String text(float v) { return fmt(v) + " ms"; }
        });
        addSlider(compControls, new Slider("Release", 10, 500, 5) {
            float get() { return fx.release; }
            void set(float v) { fx.preset = null; fx.release = v; fx.applyCompressor(); }
            String text(float v) { return fmt(v) + " ms"; }
        });
        addSlider(compControls, new Slider("Makeup", 0, 18, 0.5f) {
            float get() { return fx.makeup; }
            void set(float v) { fx.preset = null; fx.makeup = v; fx.applyCompressor(); }
            String text(float v) { return "+" + fmt(v) + " dB"; }
        });
        addSlider(compControls, new Slider("Mix", 0, 100, 5) {
            float get() { return fx.compMix; }
            void set(float v) { fx.preset = null; fx.compMix = Math.round(v); fx.applyCompressor(); }
            String text(float v) { return Math.round(v) >= 100 ? "100%" : fmt(v) + "% wet"; }
        });
        addSlider(compControls, new Slider("Low cut", 0, 300, 10) {
            float get() { return fx.scHpf; }
            void set(float v) { fx.preset = null; fx.scHpf = Math.round(v); fx.applyCompressor(); }
            String text(float v) { return v < 1 ? "Off" : fmt(v) + " Hz"; }
        });
        TextView scHint = Skin.hint(ctx, "Mix below 100% blends in the uncompressed kit (parallel compression). "
                + "Low cut stops the kick's low end from driving the compressor.");
        compControls.addView(scHint);
        comp.addView(compControls);

        // Output limiter (drums only).
        LinearLayout limRow = Skin.row(ctx, 8);
        limRow.addView(Skin.heading(ctx, "Limiter", 15), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        limText = Skin.text(ctx, "", 12, Skin.regular, Skin.MUTED);
        limRow.addView(limText);
        limSwitch = toggle("Limiter on or off");
        limRow.addView(limSwitch);
        comp.addView(limRow);
        LinearLayout limControls = Skin.column(ctx, 6);
        addSlider(limControls, new Slider("Ceiling", -6, 0, 0.5f) {
            float get() { return fx.limCeil; }
            void set(float v) { fx.limCeil = v; fx.applyLimiter(); }
            String text(float v) { return fmt(v) + " dB"; }
        });
        comp.addView(limControls);
        comp.addView(Skin.hint(ctx, "Catches the loudest hits so the drums never clip."));
        limSwitch.setOnCheckedChangeListener((b, on) -> {
            if (fx.limOn == on) return;
            fx.limOn = on;
            fx.applyLimiter();
            fx.save();
            limControls.setAlpha(on ? 1f : 0.4f);
        });
        compSwitch.setOnCheckedChangeListener((b, on) -> {
            if (fx.compOn == on) return;
            fx.compOn = on;
            fx.applyCompressor();
            fx.save();
            showEnabled();
        });
        col.addView(comp);

        // Reverb
        LinearLayout rev = card();
        revSwitch = toggle("Reverb on or off");
        rev.addView(header("Reverb", revSwitch));
        revControls = Skin.column(ctx, 8);
        // Source: the built-in (algorithmic) reverb or a recorded real space.
        LinearLayout sources = Skin.row(ctx, 6);
        String[] sourceNames = { "Built-in", "Real space" };
        for (int i = 0; i < sourceNames.length; i++) {
            final boolean ir = i == 1;
            Button b = chip(sourceNames[i]);
            b.setOnClickListener(v -> setSource(ir));
            sourceChips.add(b);
            sources.addView(b);
        }
        revControls.addView(sources);

        algoControls = Skin.column(ctx, 8);
        LinearLayout chips = Skin.row(ctx, 6);
        for (int i = 0; i < FxSettings.REVERB_TYPES.length; i++) {
            final int idx = i;
            Button b = chip(FxSettings.REVERB_TYPES[i]);
            b.setOnClickListener(v -> {
                fx.revType = idx;
                fx.applyReverb();
                fx.save();
                showChips();
            });
            typeChips.add(b);
            chips.addView(b);
        }
        algoControls.addView(chips);
        addSlider(algoControls, new Slider("Size", 0, 100, 1) {
            float get() { return fx.size; }
            void set(float v) { fx.size = Math.round(v); fx.applyReverb(); }
            String text(float v) { return fmt(v) + "%"; }
        });
        addSlider(algoControls, new Slider("Decay", 0.2f, 6, 0.1f) {
            float get() { return fx.decay; }
            void set(float v) { fx.decay = v; fx.applyReverb(); }
            String text(float v) { return fmt(v) + " s"; }
        });
        revControls.addView(algoControls);

        irControls = Skin.column(ctx, 4);
        LinearLayout pick = Skin.row(ctx, 8);
        pick.addView(Skin.text(ctx, "Space", 13, Skin.regular, Skin.BODY2),
                new LinearLayout.LayoutParams(Skin.dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        irName = Skin.text(ctx, "", 14, Skin.semi, Skin.INK);
        irName.setMinHeight(Skin.dp(40));
        irName.setGravity(Gravity.CENTER_VERTICAL);
        irName.setContentDescription("Choose a space");
        irName.setOnClickListener(v -> pickSpace());
        pick.addView(irName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        irControls.addView(pick);
        irStatus = Skin.text(ctx, "", 12, Skin.regular, Skin.MUTED);
        irControls.addView(irStatus);
        irCredit = Skin.hint(ctx, "");
        irControls.addView(irCredit);
        revControls.addView(irControls);

        addSlider(revControls, new Slider("Mix", 0, 100, 1) {
            float get() { return fx.mix; }
            void set(float v) { fx.mix = Math.round(v); fx.applyReverb(); }
            String text(float v) { return fmt(v) + "%"; }
        });
        TextView sendLabel = Skin.label(ctx, "Reverb send per pad group");
        sendLabel.setPadding(0, Skin.dp(4), 0, 0);
        revControls.addView(sendLabel);
        for (int i = 0; i < FxSettings.SEND_GROUPS.length; i++) {
            final int idx = i;
            addSlider(revControls, new Slider(FxSettings.SEND_GROUPS[i], 0, 100, 1) {
                float get() { return fx.sends[idx]; }
                void set(float v) { fx.sends[idx] = Math.round(v); fx.applySend(idx); }
                String text(float v) { return fmt(v) + "%"; }
            });
        }
        rev.addView(revControls);
        revSwitch.setOnCheckedChangeListener((b, on) -> {
            if (fx.revOn == on) return;
            fx.revOn = on;
            fx.applyReverb();
            fx.save();
            showEnabled();
        });
        col.addView(rev);

        // Real spaces store.
        LinearLayout spaces = card();
        spaces.addView(Skin.heading(ctx, "Real spaces", 17));
        spaces.addView(Skin.hint(ctx, "Recordings of real rooms to use as the reverb (impulse responses). "
                + "Download a pack, then pick Real space above."));
        irStore = new IrStorePanel(ctx, this::onSpacesChanged);
        spaces.addView(irStore.view());
        col.addView(spaces);

        TextView note = Skin.hint(ctx, "FX settings save with the kit, so each kit can sound different. "
                + "Compressor sits on the drum bus only, so the click and play-along track are not squashed.");
        note.setPadding(Skin.dp(2), 0, Skin.dp(2), 0);
        col.addView(note);
        kitNote = Skin.label(ctx, "");
        kitNote.setPadding(Skin.dp(2), 0, Skin.dp(2), 0);
        col.addView(kitNote);

        refresh(null);
    }

    /** Call when a kit has loaded (null = none): switches to its settings. */
    private String currentKit;

    void onKitLoaded(String kitPath) {
        currentKit = kitPath;
        fx.loadForKit(kitPath);
        refresh(kitPath);
    }

    /** Call when the FX tab is shown or hidden: runs the meter only while visible. */
    void setVisible(boolean on) {
        if (on == visible) return;
        visible = on;
        ui.removeCallbacks(meterTick);
        if (on) {
            NativeEngine.fxTakeGainReduction(); // drop the peak held while hidden
            grShown = 0;
            ui.post(meterTick);
        }
    }

    void shutdown() {
        visible = false;
        ui.removeCallbacks(meterTick);
        if (irStore != null) irStore.shutdown();
    }

    // ------------------------------------------------------------------ real spaces

    private void setSource(boolean ir) {
        if (ir && fx.irId == null) {
            java.util.List<IrCatalog.Ir> all = IrCatalog.installed();
            if (!all.isEmpty()) fx.irId = all.get(0).id();
        }
        fx.revIr = ir;
        fx.applyImpulse();
        fx.save();
        showChips();
        showSpace();
    }

    private void pickSpace() {
        java.util.List<IrCatalog.Ir> all = IrCatalog.installed();
        if (all.isEmpty()) {
            android.widget.Toast.makeText(ctx, "Download a pack under Real spaces first.", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[all.size()];
        int checked = -1;
        for (int i = 0; i < all.size(); i++) {
            IrCatalog.Ir ir = all.get(i);
            labels[i] = ir.entry.label + (ir.pack == IrCatalog.VOXENGO ? " (modelled)" : "");
            if (ir.id().equals(fx.irId)) checked = i;
        }
        new android.app.AlertDialog.Builder(ctx)
                .setTitle("Choose a space")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    fx.irId = all.get(which).id();
                    fx.revIr = true;
                    fx.applyImpulse();
                    fx.save();
                    showChips();
                    showSpace();
                    d.dismiss();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void onSpacesChanged(KitCatalog.Kit pack, boolean installed) {
        if (installed && fx.irId == null && !pack.entries.isEmpty()) {
            // First download: start using it straight away.
            fx.irId = pack.id + "/" + pack.entries.get(0).path;
            fx.revIr = true;
            fx.save();
        }
        fx.applyImpulse();
        showChips();
        showSpace();
    }

    /** Shows the chosen space, its credit and the engine's load state. */
    private void showSpace() {
        if (irName == null) return;
        algoControls.setVisibility(fx.revIr ? View.GONE : View.VISIBLE);
        irControls.setVisibility(fx.revIr ? View.VISIBLE : View.GONE);
        IrCatalog.Ir ir = IrCatalog.byId(fx.irId);
        boolean present = IrCatalog.fileOf(ir) != null;
        if (ir == null) {
            irName.setText("Choose a space ›");
            irCredit.setText("");
        } else {
            irName.setText(ir.entry.label + " ›");
            irCredit.setText(ir.pack.name + " · " + ir.pack.author + " · " + ir.pack.licence);
        }
        if (!present) {
            irStatus.setText(ir == null ? "No space chosen: the built-in reverb plays until you pick one."
                    : "This space's pack isn't downloaded: the built-in reverb plays instead.");
        } else {
            String st = NativeEngine.fxImpulseStatus();
            irStatus.setText(st.startsWith("error") ? "Couldn't load it (" + st.substring(Math.min(st.length(), 7)) + ")"
                    : "loading".equals(st) ? "Loading…" : "");
        }
        irStatus.setVisibility(irStatus.getText().length() > 0 ? View.VISIBLE : View.GONE);
        irCredit.setVisibility(ir == null ? View.GONE : View.VISIBLE);
    }

    private void refresh(String kitPath) {
        if (compSwitch == null) return;
        compSwitch.setChecked(fx.compOn);
        if (limSwitch != null) limSwitch.setChecked(fx.limOn);
        revSwitch.setChecked(fx.revOn);
        for (Slider s : sliders) s.show();
        showChips();
        showSpace();
        if (irStore != null) irStore.refresh();
        showEnabled();
        showGr(0);
        if (kitPath != null) {
            String n = new File(kitPath).getName();
            if (n.toLowerCase(Locale.ROOT).endsWith(".sfz")) n = n.substring(0, n.length() - 4);
            kitNote.setText(("Settings for " + n).toUpperCase(Locale.ROOT));
        } else {
            kitNote.setText("NO KIT LOADED · DEFAULT SETTINGS");
        }
    }

    private void showEnabled() {
        compControls.setAlpha(fx.compOn ? 1f : 0.4f);
        revControls.setAlpha(fx.revOn ? 1f : 0.4f);
    }

    private void showPresets() {
        for (int i = 0; i < presetChips.size(); i++) styleChip(presetChips.get(i), CompPresets.NAMES[i].equals(fx.preset));
    }

    private void applyPreset(int idx) {
        if (mixer == null) return;
        float peak = NativeEngine.fxBusPeakDb();
        CompPresets.apply(idx, fx, mixer, peak);
        mixer.apply();
        mixer.save();
        if (mixerChanged != null) mixerChanged.run();
        fx.apply();
        fx.save();
        refresh(currentKit);
        android.widget.Toast.makeText(ctx, peak > -60f
                ? String.format(Locale.ROOT, "%s: thresholds set from your last peak (%.0f dBFS)", CompPresets.NAMES[idx], peak)
                : CompPresets.NAMES[idx] + ": nothing played yet, so thresholds assume a typical level",
                android.widget.Toast.LENGTH_SHORT).show();
    }

    private void showChips() {
        showPresets();
        for (int i = 0; i < sourceChips.size(); i++) styleChip(sourceChips.get(i), (i == 1) == fx.revIr);
        for (int i = 0; i < typeChips.size(); i++) styleChip(typeChips.get(i), i == fx.revType);
    }

    private void styleChip(Button b, boolean on) {
        b.setBackground(on ? Skin.rounded(Skin.INK, Skin.INK, 1.5f, 6) : Skin.rounded(0, CHIP_EDGE, 1.5f, 6));
        b.setTextColor(on ? Skin.PAPER : Skin.INK);
        b.setSelected(on);
    }

    /** ~30 Hz meter: peak since the last poll, falling back at 20 dB/s. */
    private final Runnable meterTick = new Runnable() {
        @Override
        public void run() {
            if (!visible) return;
            float peak = fx.compOn ? NativeEngine.fxTakeGainReduction() : 0f;
            if (fx.revIr && ++statusTicks % 10 == 0) showSpace(); // IR load state, ~3 Hz
            if (limText != null) {
                float lim = fx.limOn ? NativeEngine.fxTakeLimiterReduction() : 0f;
                limShown = Math.max(lim, limShown - 20f * 0.033f);
                limText.setText(limShown > 0.05f ? String.format(Locale.ROOT, "-%.1f dB", limShown) : "");
            }
            grShown = Math.max(peak, grShown - 20f * 0.033f);
            showGr(grShown);
            ui.postDelayed(this, 33);
        }
    };

    private void showGr(float db) {
        float d = Math.max(0f, db);
        grMeter.set(Math.min(1f, d / 12f));
        grText.setText(String.format(Locale.ROOT, "-%.1f dB", d));
    }

    // ------------------------------------------------------------------ Play tab

    /** The Play tab's master volume row. */
    View buildMasterRow() {
        LinearLayout row = Skin.row(ctx, 12);
        row.setBackground(Skin.rounded(Skin.CARD, Skin.RULE, 1, 8));
        row.setPadding(Skin.dp(14), Skin.dp(6), Skin.dp(14), Skin.dp(6));
        TextView label = Skin.label(ctx, "Master");
        row.addView(label, new LinearLayout.LayoutParams(Skin.dp(56), ViewGroup.LayoutParams.WRAP_CONTENT));
        masterBar = new SeekBar(ctx);
        masterBar.setContentDescription("Master volume");
        masterBar.setMax(100);
        masterBar.setProgress(fx.master);
        Skin.seekBar(masterBar);
        masterValue = Skin.text(ctx, String.valueOf(fx.master), 12, Skin.regular, Skin.INK);
        masterValue.setGravity(Gravity.END);
        masterBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (!fromUser) return;
                fx.setMaster(p);
                masterValue.setText(String.valueOf(p));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                fx.saveMaster();
            }
        });
        row.addView(masterBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(masterValue, new LinearLayout.LayoutParams(Skin.dp(30), ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    // ------------------------------------------------------------------ widgets

    /** A labelled slider over a float range with a fixed step. */
    private abstract class Slider {
        final String label;
        final float min, max, step;
        SeekBar bar;
        TextView value;

        Slider(String label, float min, float max, float step) {
            this.label = label;
            this.min = min;
            this.max = max;
            this.step = step;
        }

        abstract float get();

        abstract void set(float v);

        abstract String text(float v);

        float valueAt(int p) {
            return Math.min(max, min + p * step);
        }

        void show() {
            float v = get();
            bar.setProgress(Math.round((v - min) / step));
            value.setText(text(valueAt(bar.getProgress())));
        }
    }

    private void addSlider(LinearLayout parent, Slider s) {
        LinearLayout row = Skin.row(ctx, 8);
        TextView label = Skin.text(ctx, s.label, 13, Skin.regular, Skin.BODY2);
        row.addView(label, new LinearLayout.LayoutParams(Skin.dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        s.bar = new SeekBar(ctx);
        s.bar.setContentDescription(s.label);
        s.bar.setMax(Math.round((s.max - s.min) / s.step));
        Skin.seekBar(s.bar);
        s.value = Skin.text(ctx, "", 12, Skin.regular, Skin.INK);
        s.value.setGravity(Gravity.END);
        s.bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar b, int p, boolean fromUser) {
                if (!fromUser) return;
                float v = s.valueAt(p);
                s.set(v);
                s.value.setText(s.text(v));
            }

            @Override
            public void onStartTrackingTouch(SeekBar b) {}

            @Override
            public void onStopTrackingTouch(SeekBar b) {
                fx.save();
                showPresets();
            }
        });
        row.addView(s.bar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(s.value, new LinearLayout.LayoutParams(Skin.dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        sliders.add(s);
        parent.addView(row);
    }

    private static String fmt(float v) {
        if (Math.abs(v - Math.round(v)) < 0.001f) return String.valueOf(Math.round(v));
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private LinearLayout card() {
        LinearLayout c = Skin.column(ctx, 8);
        c.setBackground(Skin.rounded(Skin.CARD, Skin.RULE, 1, 8));
        c.setPadding(Skin.dp(14), Skin.dp(14), Skin.dp(14), Skin.dp(14));
        return c;
    }

    private View header(String title, Switch sw) {
        LinearLayout h = Skin.row(ctx, 8);
        h.addView(Skin.heading(ctx, title, 17), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        h.addView(sw);
        return h;
    }

    private Switch toggle(String description) {
        Switch sw = new Switch(ctx);
        sw.setContentDescription(description);
        sw.setThumbTintList(ColorStateList.valueOf(0xFFE4E6E9));
        sw.setTrackTintList(new ColorStateList(
                new int[][] { { android.R.attr.state_checked }, {} }, new int[] { Skin.SIGNAL, SWITCH_OFF }));
        return sw;
    }

    private Button chip(String text) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setTypeface(Skin.semi);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setMinHeight(Skin.dp(36));
        b.setMinimumHeight(Skin.dp(36));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(Skin.dp(14), 0, Skin.dp(14), 0);
        b.setStateListAnimator(null);
        return b;
    }

    /** Gain reduction bar: fills from the right, as in the mockup. */
    private static final class GrMeter extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float value;

        GrMeter(Context c) {
            super(c);
            track.setColor(Skin.TRACK);
            fill.setColor(Skin.SIGNAL);
        }

        void set(float v) {
            if (v == value) return;
            value = v;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), rad = h / 2f;
            r.set(0, 0, w, h);
            c.drawRoundRect(r, rad, rad, track);
            if (value > 0) {
                r.set(w - Math.max(h, w * value), 0, w, h);
                c.drawRoundRect(r, rad, rad, fill);
            }
        }
    }
}
