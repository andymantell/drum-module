package dev.drummodule.proto;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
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

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The Mix tab: a Mixer / Effects / Outputs switch over three pages.
 *  - Mixer: volume, pan, tuning, mute and solo per pad, saved with the kit.
 *  - Effects: the FX page (FxTab).
 *  - Outputs: which interface outputs the main mix, each pad, the click and
 *    the play-along audio go to (RoutingSettings, one setting for the app).
 */
final class MixTab {
    static final int PAGE_MIXER = 0, PAGE_FX = 1, PAGE_OUTPUTS = 2;
    static final String[] PAGE_NAMES = { "Mixer", "Effects", "Outputs" };

    interface Host {
        /** Direct USB is streaming. */
        boolean usbRunning();
        /** Channels the running USB stream was asked for when it started (0 if not running). */
        int usbStartedFor();
        /** Restarts direct USB so it opens the outputs the routing needs. */
        void restartUsb();
        /** The page changed (for the title). */
        void onMixPageChanged();
    }

    private final Context ctx;
    private final MixerSettings mix;
    private final RoutingSettings routing;
    private final FxTab fxTab;
    private final Host host;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Button[] segButtons = new Button[3];
    private final View[] pages = new View[3];
    private int page = PAGE_MIXER;
    private boolean visible;
    private boolean kitLoaded;

    // Mixer page
    private final ChannelStrip[] strips = new ChannelStrip[MixerSettings.COUNT];
    private TextView mixerState, mixerKit;
    private final float[] peaks = new float[MixerSettings.COUNT];
    private final float[] shown = new float[MixerSettings.COUNT];

    // Outputs page
    private TextView outputsStatus;
    private Button restartButton;
    private LinearLayout outputsRows;
    private int offeredOutputs = -1;

    MixTab(Context ctx, MixerSettings mix, RoutingSettings routing, FxTab fxTab, Host host) {
        this.ctx = ctx;
        this.mix = mix;
        this.routing = routing;
        this.fxTab = fxTab;
        this.host = host;
    }

    /** The Mixer / Effects / Outputs switch, kept above the scrolling page. */
    View buildSegBar() {
        LinearLayout seg = new LinearLayout(ctx);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(Skin.rounded(Skin.CARD, Skin.CARD, 0, 6));
        seg.setPadding(Skin.dp(4), Skin.dp(4), Skin.dp(4), Skin.dp(4));
        for (int i = 0; i < PAGE_NAMES.length; i++) {
            final int p = i;
            Button b = new Button(ctx);
            b.setText(PAGE_NAMES[i]);
            b.setAllCaps(false);
            b.setTypeface(Skin.semi);
            b.setTextSize(14);
            b.setMinHeight(Skin.dp(40));
            b.setMinimumHeight(Skin.dp(40));
            b.setStateListAnimator(null);
            b.setOnClickListener(v -> showPage(p));
            segButtons[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Skin.dp(40), 1);
            if (i > 0) lp.leftMargin = Skin.dp(4);
            seg.addView(b, lp);
        }
        styleSeg();
        return seg;
    }

    /** Fills a page column with the three pages (one visible at a time). */
    void buildPages(LinearLayout col) {
        LinearLayout mixer = Skin.column(ctx, 10);
        buildMixer(mixer);
        LinearLayout fx = Skin.column(ctx, 14);
        fxTab.buildPage(fx);
        LinearLayout outs = Skin.column(ctx, 12);
        buildOutputs(outs);
        pages[PAGE_MIXER] = mixer;
        pages[PAGE_FX] = fx;
        pages[PAGE_OUTPUTS] = outs;
        for (View v : pages) col.addView(v);
        showPage(PAGE_MIXER);
    }

    String title() {
        return page == PAGE_FX ? "Effects" : PAGE_NAMES[page];
    }

    void showPage(int p) {
        page = p;
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] != null) pages[i].setVisibility(i == p ? View.VISIBLE : View.GONE);
        }
        styleSeg();
        fxTab.setVisible(visible && p == PAGE_FX);
        if (p == PAGE_OUTPUTS) refreshOutputs();
        startMeters();
        if (visible) host.onMixPageChanged();
    }

    private void styleSeg() {
        for (int i = 0; i < segButtons.length; i++) {
            Button b = segButtons[i];
            if (b == null) continue;
            boolean on = i == page;
            b.setBackground(Skin.rounded(on ? Skin.INK : 0, 0, 0, 5));
            b.setTextColor(on ? Skin.PAPER : Skin.INK);
            b.setSelected(on);
        }
    }

    /** Call when the Mix tab is shown or hidden. */
    void setVisible(boolean on) {
        visible = on;
        fxTab.setVisible(on && page == PAGE_FX);
        if (on && page == PAGE_OUTPUTS) refreshOutputs();
        startMeters();
    }

    void shutdown() {
        visible = false;
        ui.removeCallbacksAndMessages(null);
        fxTab.shutdown();
    }

    /** A kit has loaded (null = none): switch to its mixer settings. */
    /** Re-reads every strip from the settings (after a compression preset changed them). */
    void refreshStrips() {
        for (ChannelStrip s : strips) if (s != null) s.show();
    }

    void onKitLoaded(String kitPath) {
        mix.loadForKit(kitPath);
        kitLoaded = kitPath != null;
        if (strips[0] == null) return;
        for (ChannelStrip s : strips) s.show();
        if (kitPath != null) {
            String n = new File(kitPath).getName();
            if (n.toLowerCase(Locale.ROOT).endsWith(".sfz")) n = n.substring(0, n.length() - 4);
            mixerKit.setText(("Mixer for " + n).toUpperCase(Locale.ROOT));
        } else {
            mixerKit.setText("NO KIT LOADED");
        }
        showMixerState();
    }

    /** Call after the pads' availability changed (kit loaded): dims pads the kit has no sound for. */
    void refreshAvailability() {
        if (strips[0] == null) return;
        for (ChannelStrip s : strips) s.showAvailable();
    }

    /** Call when the audio output changed (USB started or stopped). */
    void onOutputChanged() {
        if (outputsStatus != null && visible && page == PAGE_OUTPUTS) refreshOutputs();
    }

    // ------------------------------------------------------------------ mixer

    private void buildMixer(LinearLayout col) {
        mixerKit = Skin.label(ctx, "NO KIT LOADED");
        mixerKit.setPadding(Skin.dp(2), 0, Skin.dp(2), 0);
        col.addView(mixerKit);
        mixerState = Skin.hint(ctx, "");
        mixerState.setVisibility(View.GONE);
        col.addView(mixerState);
        for (int c : MixerSettings.DISPLAY_ORDER) {
            strips[c] = new ChannelStrip(c);
            col.addView(strips[c].view);
        }
        TextView note = Skin.hint(ctx, "The mixer saves with the kit. Tuning changes hits from the next one on. "
                + "Long-press a value to reset it. Solo is not saved.");
        note.setPadding(Skin.dp(2), Skin.dp(2), Skin.dp(2), 0);
        col.addView(note);
        Button reset = new Button(ctx);
        reset.setText("Reset mixer for this kit");
        Skin.outline(reset);
        reset.setOnClickListener(v -> {
            mix.reset();
            for (ChannelStrip s : strips) s.show();
        });
        col.addView(reset, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Skin.dp(44)));
    }

    private void showMixerState() {
        String s = NativeEngine.mixerState();
        int colon = s.indexOf(':');
        int state = colon > 0 ? Integer.parseInt(s.substring(0, colon)) : 1;
        String why = colon >= 0 ? s.substring(colon + 1) : "";
        String text = null;
        if (state == 0) {
            text = "This kit can be retuned per pad, but its volume, pan and outputs can't be split by pad ("
                    + why + "). Those controls act on the whole kit through Other sounds.";
        } else if (state < 0 && !why.isEmpty()) {
            text = "Per-pad mixing isn't available for this kit (" + why + ").";
        }
        mixerState.setText(text == null ? "" : text);
        mixerState.setVisibility(text == null ? View.GONE : View.VISIBLE);
    }

    private void startMeters() {
        ui.removeCallbacks(meterTick);
        if (visible && page == PAGE_MIXER) {
            NativeEngine.mixTakePeaks(peaks); // drop peaks held while hidden
            java.util.Arrays.fill(shown, 0f);
            ui.post(meterTick);
        }
    }

    /** ~30 Hz level meters: peak since the last poll, falling back at 30 dB/s. */
    private final Runnable meterTick = new Runnable() {
        @Override
        public void run() {
            if (!visible || page != PAGE_MIXER) return;
            NativeEngine.mixTakePeaks(peaks);
            for (int c = 0; c < MixerSettings.COUNT; c++) {
                // -48..0 dBFS across the meter.
                float db = peaks[c] > 1e-5f ? (float) (20 * Math.log10(peaks[c])) : -100f;
                float v = Math.max(0f, Math.min(1f, (db + 48f) / 48f));
                shown[c] = Math.max(v, shown[c] - 30f / 48f * 0.033f);
                ChannelStrip st = strips[c];
                if (st != null) {
                    st.meter.set(shown[c]);
                    if (mix.compOn[c]) {
                        float gr = NativeEngine.mixTakeCompReduction(c);
                        st.grShown = Math.max(gr, st.grShown - 20f * 0.033f);
                        st.compGr.setText(st.grShown > 0.05f ? String.format(java.util.Locale.ROOT, "-%.1f", st.grShown) : "");
                    }
                }
            }
            ui.postDelayed(this, 33);
        }
    };

    /** The per-pad compressor editor (the strip's C button). */
    private void editComp(int ch, ChannelStrip strip) {
        LinearLayout box = Skin.column(ctx, 6);
        box.setPadding(Skin.dp(20), Skin.dp(8), Skin.dp(20), Skin.dp(4));
        android.widget.Switch on = new android.widget.Switch(ctx);
        on.setText("Compressor on");
        on.setChecked(mix.compOn[ch]);
        box.addView(on);
        final Runnable push = () -> mix.applyComp(ch);
        box.addView(compRow("Threshold", -50, 0, 1, mix.compThr[ch], v -> { mix.compThr[ch] = v; push.run(); }, v -> fmt(v) + " dB"));
        box.addView(compRow("Ratio", 1, 20, 0.5f, mix.compRatio[ch], v -> { mix.compRatio[ch] = v; push.run(); }, v -> fmt(v) + ":1"));
        box.addView(compRow("Attack", 0.5f, 50, 0.5f, mix.compAttack[ch], v -> { mix.compAttack[ch] = v; push.run(); }, v -> fmt(v) + " ms"));
        box.addView(compRow("Release", 10, 500, 5, mix.compRelease[ch], v -> { mix.compRelease[ch] = v; push.run(); }, v -> fmt(v) + " ms"));
        box.addView(compRow("Makeup", 0, 18, 0.5f, mix.compMakeup[ch], v -> { mix.compMakeup[ch] = v; push.run(); }, v -> "+" + fmt(v) + " dB"));
        box.addView(Skin.hint(ctx, "Compresses this pad on its own, before its volume fader (so it also applies on a separate output)."));
        on.setOnCheckedChangeListener((b, isOn) -> {
            mix.compOn[ch] = isOn;
            push.run();
        });
        Skin.styleTree(box);
        new android.app.AlertDialog.Builder(ctx)
                .setTitle(MixerSettings.NAMES[ch] + " compressor")
                .setView(box)
                .setPositiveButton("Done", null)
                .setOnDismissListener(d -> {
                    mix.save();
                    strip.showButtons();
                })
                .show();
    }

    private interface FloatSet { void set(float v); }
    private interface FloatText { String text(float v); }

    private View compRow(String label, float min, float max, float step, float value, FloatSet set, FloatText text) {
        LinearLayout row = Skin.row(ctx, 8);
        row.addView(Skin.text(ctx, label, 13, Skin.regular, Skin.BODY2),
                new LinearLayout.LayoutParams(Skin.dp(72), ViewGroup.LayoutParams.WRAP_CONTENT));
        SeekBar bar = new SeekBar(ctx);
        bar.setContentDescription(label);
        bar.setMax(Math.round((max - min) / step));
        bar.setProgress(Math.round((value - min) / step));
        Skin.seekBar(bar);
        TextView val = Skin.text(ctx, text.text(value), 12, Skin.regular, Skin.INK);
        val.setGravity(android.view.Gravity.END);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar b, int p, boolean fromUser) {
                if (!fromUser) return;
                float v = Math.min(max, min + p * step);
                set.set(v);
                val.setText(text.text(v));
            }

            @Override
            public void onStartTrackingTouch(SeekBar b) {}

            @Override
            public void onStopTrackingTouch(SeekBar b) {}
        });
        row.addView(bar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(val, new LinearLayout.LayoutParams(Skin.dp(60), ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /** One pad's card: name, meter, mute/solo, then volume, pan and tune. */
    private final class ChannelStrip {
        final int ch;
        final LinearLayout view;
        final Skin.Meter meter;
        final Button muteB, soloB, compB;
        final TextView compGr;
        float grShown;
        final TextView name, absent;
        final LinearLayout controls;
        final List<Slider> sliders = new ArrayList<>();

        ChannelStrip(int ch) {
            this.ch = ch;
            view = Skin.column(ctx, 4);
            view.setBackground(Skin.rounded(Skin.CARD, Skin.RULE, 1, 8));
            view.setPadding(Skin.dp(14), Skin.dp(10), Skin.dp(14), Skin.dp(10));
            LinearLayout head = Skin.row(ctx, 8);
            name = Skin.text(ctx, MixerSettings.NAMES[ch], 15, Skin.semi, Skin.INK);
            head.addView(name, new LinearLayout.LayoutParams(Skin.dp(104), ViewGroup.LayoutParams.WRAP_CONTENT));
            meter = new Skin.Meter(ctx);
            meter.setContentDescription(MixerSettings.NAMES[ch] + " level");
            head.addView(meter, new LinearLayout.LayoutParams(0, Skin.dp(6), 1));
            muteB = toggleChip("M", MixerSettings.NAMES[ch] + " mute");
            soloB = toggleChip("S", MixerSettings.NAMES[ch] + " solo");
            compGr = Skin.text(ctx, "", 11, Skin.regular, Skin.MUTED);
            head.addView(compGr);
            compB = toggleChip("C", MixerSettings.NAMES[ch] + " compressor");
            head.addView(compB, new LinearLayout.LayoutParams(Skin.dp(36), Skin.dp(32)));
            head.addView(muteB, new LinearLayout.LayoutParams(Skin.dp(36), Skin.dp(32)));
            head.addView(soloB, new LinearLayout.LayoutParams(Skin.dp(36), Skin.dp(32)));
            view.addView(head);
            absent = Skin.hint(ctx, "No sound for this pad in the kit.");
            absent.setVisibility(View.GONE);
            view.addView(absent);
            controls = Skin.column(ctx, 0);
            view.addView(controls);
            addSlider(new Slider("Volume", MixerSettings.VOL_MIN, MixerSettings.VOL_MAX, 0.5f, 0f) {
                float get() { return mix.volume[ch]; }
                void set(float v) { mix.volume[ch] = v; mix.applyLevel(ch); }
                String text(float v) { return v <= MixerSettings.VOL_MIN ? "Off" : (v > 0 ? "+" : "") + fmt(v) + " dB"; }
            });
            addSlider(new Slider("Pan", -100, 100, 5, 0f) {
                float get() { return mix.pan[ch]; }
                void set(float v) { mix.pan[ch] = Math.round(v); mix.applyLevel(ch); }
                String text(float v) {
                    int p = Math.round(v);
                    return p == 0 ? "Centre" : (p < 0 ? "L " + (-p) : "R " + p);
                }
            });
            addSlider(new Slider("Tune", -MixerSettings.TUNE_RANGE, MixerSettings.TUNE_RANGE, 0.1f, 0f) {
                float get() { return mix.tune[ch]; }
                void set(float v) { mix.tune[ch] = v; mix.applyTune(ch); }
                String text(float v) { return Math.abs(v) < 0.05f ? "0 st" : (v > 0 ? "+" : "") + fmt(v) + " st"; }
            });
            muteB.setOnClickListener(v -> {
                mix.mute[ch] = !mix.mute[ch];
                mix.applyLevel(ch);
                mix.save();
                showButtons();
            });
            compB.setOnClickListener(v -> editComp(ch, this));
            soloB.setOnClickListener(v -> {
                mix.solo[ch] = !mix.solo[ch];
                mix.applyLevel(ch);
                showButtons();
            });
            show();
        }

        void show() {
            for (Slider s : sliders) s.show();
            showButtons();
            showAvailable();
        }

        void showAvailable() {
            boolean has = true;
            String id = MixerSettings.PAD_IDS[ch];
            if (id != null) {
                for (PadStageView.Pad p : PadStageView.PADS) if (p.id.equals(id)) has = p.available;
            }
            absent.setVisibility(has || !kitLoaded ? View.GONE : View.VISIBLE);
            name.setTextColor(has ? Skin.INK : Skin.MUTED);
            controls.setAlpha(has ? 1f : 0.45f);
        }

        void showButtons() {
            styleChip(muteB, mix.mute[ch], Skin.INK);
            styleChip(soloB, mix.solo[ch], Skin.SIGNAL);
            styleChip(compB, mix.compOn[ch], Skin.INK);
            if (!mix.compOn[ch]) compGr.setText("");
            meter.setAlpha(mix.mute[ch] ? 0.35f : 1f);
        }

        void addSlider(Slider s) {
            LinearLayout row = Skin.row(ctx, 8);
            row.addView(Skin.text(ctx, s.label, 13, Skin.regular, Skin.BODY2),
                    new LinearLayout.LayoutParams(Skin.dp(58), ViewGroup.LayoutParams.WRAP_CONTENT));
            s.bar = new SeekBar(ctx);
            s.bar.setContentDescription(MixerSettings.NAMES[ch] + " " + s.label.toLowerCase(Locale.ROOT));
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
                    mix.save();
                }
            });
            s.value.setOnLongClickListener(v -> {
                s.set(s.reset);
                s.show();
                mix.save();
                return true;
            });
            row.addView(s.bar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(s.value, new LinearLayout.LayoutParams(Skin.dp(58), ViewGroup.LayoutParams.WRAP_CONTENT));
            sliders.add(s);
            controls.addView(row);
        }
    }

    /** A labelled slider over a float range with a fixed step. */
    private abstract static class Slider {
        final String label;
        final float min, max, step, reset;
        SeekBar bar;
        TextView value;

        Slider(String label, float min, float max, float step, float reset) {
            this.label = label;
            this.min = min;
            this.max = max;
            this.step = step;
            this.reset = reset;
        }

        abstract float get();

        abstract void set(float v);

        abstract String text(float v);

        float valueAt(int p) {
            return Math.min(max, min + p * step);
        }

        void show() {
            bar.setProgress(Math.round((get() - min) / step));
            value.setText(text(valueAt(bar.getProgress())));
        }
    }

    private Button toggleChip(String text, String description) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setContentDescription(description);
        b.setAllCaps(false);
        b.setTypeface(Skin.semi);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(0, 0, 0, 0);
        b.setStateListAnimator(null);
        return b;
    }

    private static void styleChip(Button b, boolean on, int onColor) {
        b.setBackground(on ? Skin.rounded(onColor, onColor, 1.5f, 6) : Skin.rounded(0, 0xFF8E9299, 1.5f, 6));
        b.setTextColor(on ? Skin.PAPER : Skin.INK);
        b.setSelected(on);
    }

    private static String fmt(float v) {
        if (Math.abs(v - Math.round(v)) < 0.001f) return String.valueOf(Math.round(v));
        return String.format(Locale.ROOT, "%.1f", v);
    }

    // ------------------------------------------------------------------ outputs

    private void buildOutputs(LinearLayout col) {
        LinearLayout status = Skin.card(ctx);
        status.addView(Skin.label(ctx, "Interface"));
        outputsStatus = Skin.body(ctx, "");
        status.addView(outputsStatus);
        restartButton = Skin.button(ctx, "Restart audio to open these outputs", v -> host.restartUsb());
        restartButton.setVisibility(View.GONE);
        status.addView(restartButton, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(status);
        outputsRows = Skin.column(ctx, 12);
        col.addView(outputsRows);
        TextView note = Skin.hint(ctx, "Pads on their own outputs leave the main mix and play dry: their mixer "
                + "volume and pan still apply, but not the compressor or reverb. Tick “also in main mix” to "
                + "keep them in the main mix as well. For a click only you hear, route Click to the outputs your "
                + "headphones listen to. Routing is the same for every kit.");
        note.setPadding(Skin.dp(2), 0, Skin.dp(2), 0);
        col.addView(note);
    }

    /** Rebuilds the routing rows (when the number of outputs to offer changed) and the status line. */
    private void refreshOutputs() {
        if (outputsStatus == null) return;
        int outputs = routing.outputsToOffer();
        if (outputs != offeredOutputs) {
            offeredOutputs = outputs;
            buildOutputRows(outputs);
        }
        int running = NativeEngine.outputChannels();
        int needed = NativeEngine.mixChannelsNeeded();
        String text;
        boolean offerRestart = false;
        if (host.usbRunning()) {
            text = "Direct USB, " + running + " outputs.";
            if (needed > running) {
                if (host.usbStartedFor() < needed) {
                    text += " This routing uses outputs up to " + needed + ": restart the interface to open them. "
                            + "Until then those routes play through the main mix.";
                    offerRestart = true;
                } else {
                    text += " The interface has no more outputs than that, so routes above output " + running
                            + " play through the main mix.";
                }
            }
        } else {
            text = "Phone audio (2 outputs). Separate outputs work with your interface on direct USB; "
                    + "until then everything plays through the main mix.";
        }
        outputsStatus.setText(text);
        restartButton.setVisibility(offerRestart ? View.VISIBLE : View.GONE);
    }

    private void buildOutputRows(int outputs) {
        outputsRows.removeAllViews();
        // Main mix
        LinearLayout main = Skin.card(ctx);
        main.addView(Skin.label(ctx, "Main mix"));
        int pairs = Math.max(1, outputs / 2);
        String[] pairLabels = new String[pairs];
        for (int p = 0; p < pairs; p++) pairLabels[p] = "Outputs " + (p * 2 + 1) + "-" + (p * 2 + 2);
        Spinner mainSpin = spinner(pairLabels, Math.min(pairs - 1, routing.mainFirst / 2));
        mainSpin.setContentDescription("Main mix outputs");
        mainSpin.setOnItemSelectedListener(new Picked(() -> routing.mainFirst / 2, pos -> {
            routing.mainFirst = pos * 2;
            changed();
        }));
        main.addView(row("Main outputs", mainSpin, null));
        outputsRows.addView(main);

        int[] dests = RoutingSettings.destinations(outputs);
        String[] destLabels = new String[dests.length];
        for (int i = 0; i < dests.length; i++) destLabels[i] = RoutingSettings.destLabel(dests[i]);

        LinearLayout padsCard = Skin.card(ctx);
        padsCard.addView(Skin.label(ctx, "Pads"));
        for (int c : MixerSettings.DISPLAY_ORDER) {
            final int ch = c;
            padsCard.addView(routeRow(MixerSettings.NAMES[c], dests, destLabels,
                    () -> routing.padDest[ch], d -> routing.padDest[ch] = d,
                    () -> routing.padAlsoMain[ch], a -> routing.padAlsoMain[ch] = a));
        }
        outputsRows.addView(padsCard);

        LinearLayout srcCard = Skin.card(ctx);
        srcCard.addView(Skin.label(ctx, "Click and play-along"));
        for (int s = 0; s < RoutingSettings.SOURCES; s++) {
            final int src = s;
            srcCard.addView(routeRow(RoutingSettings.SOURCE_NAMES[s], dests, destLabels,
                    () -> routing.srcDest[src], d -> routing.srcDest[src] = d,
                    () -> routing.srcAlsoMain[src], a -> routing.srcAlsoMain[src] = a));
        }
        outputsRows.addView(srcCard);
    }

    private interface IntGet { int get(); }
    private interface IntSet { void set(int v); }
    private interface BoolGet { boolean get(); }
    private interface BoolSet { void set(boolean v); }

    private View routeRow(String name, int[] dests, String[] labels, IntGet get, IntSet set, BoolGet getAlso,
            BoolSet setAlso) {
        int sel = 0;
        for (int i = 0; i < dests.length; i++) if (dests[i] == get.get()) sel = i;
        Spinner sp = spinner(labels, sel);
        sp.setContentDescription(name + " output");
        CheckBox also = new CheckBox(ctx);
        also.setText("also in main mix");
        also.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        also.setChecked(getAlso.get());
        also.setVisibility(get.get() == RoutingSettings.MAIN ? View.GONE : View.VISIBLE);
        Skin.styleTree(also);
        also.setOnCheckedChangeListener((b, on) -> {
            if (on == getAlso.get()) return;
            setAlso.set(on);
            changed();
        });
        sp.setOnItemSelectedListener(new Picked(() -> {
            int cur = get.get();
            for (int i = 0; i < dests.length; i++) if (dests[i] == cur) return i;
            return 0;
        }, pos -> {
            set.set(dests[pos]);
            also.setVisibility(dests[pos] == RoutingSettings.MAIN ? View.GONE : View.VISIBLE);
            changed();
        }));
        return row(name, sp, also);
    }

    private View row(String name, Spinner sp, View under) {
        LinearLayout r = Skin.column(ctx, 0);
        LinearLayout line = Skin.row(ctx, 8);
        line.addView(Skin.text(ctx, name, 14, Skin.regular, Skin.BODY2),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        line.addView(sp, new LinearLayout.LayoutParams(Skin.dp(170), ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(line);
        if (under != null) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.END;
            r.addView(under, lp);
        }
        return r;
    }

    private void changed() {
        routing.apply();
        routing.save();
        refreshOutputs();
    }

    private Spinner spinner(String[] items, int selection) {
        Spinner s = new Spinner(ctx);
        ArrayAdapter<String> a = new ArrayAdapter<String>(ctx, android.R.layout.simple_spinner_item, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                if (v instanceof TextView) {
                    TextView t = (TextView) v;
                    t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                    t.setTypeface(Skin.semi);
                    t.setTextColor(Skin.INK);
                }
                return v;
            }
        };
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(a);
        s.setSelection(Math.max(0, Math.min(items.length - 1, selection)), false);
        return s;
    }

    /** Spinner listener that ignores the selection the spinner reports when it is first laid out. */
    private static final class Picked implements AdapterView.OnItemSelectedListener {
        private final IntGet current;
        private final IntSet onPick;

        Picked(IntGet current, IntSet onPick) {
            this.current = current;
            this.onPick = onPick;
        }

        @Override
        public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
            if (position != current.get()) onPick.set(position);
        }

        @Override
        public void onNothingSelected(AdapterView<?> parent) {}
    }
}
