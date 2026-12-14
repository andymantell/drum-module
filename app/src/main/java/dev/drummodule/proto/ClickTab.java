package dev.drummodule.proto;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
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

import java.util.ArrayList;
import java.util.List;

/**
 * The metronome UI from the mockup: the Click tab and the Click card of the
 * Play tab's quick strip. Both show the same engine state; settings live in
 * ClickSettings.
 */
final class ClickTab {
    private static final int CHIP_EDGE = 0xFF8E9299;
    private static final int DOT_OFF = Skin.RULE;

    private final Context ctx;
    private final ClickSettings settings;
    private final Handler ui = new Handler(Looper.getMainLooper());

    // Click tab
    private TextView bigBpm, levelValue;
    private SeekBar tempoBar;
    private LinearLayout bigBeats;
    private final List<Button> startButtons = new ArrayList<>();
    private final List<Button> sigChips = new ArrayList<>(), soundChips = new ArrayList<>();
    // Quick strip
    private TextView stripBpm;
    private LinearLayout stripBeats;

    private int shownBeat = -2, shownBeats = -1;
    private boolean shownRunning = true;
    private boolean ticking;

    ClickTab(Context ctx, ClickSettings settings) {
        this.ctx = ctx;
        this.settings = settings;
    }

    ClickSettings settings() {
        return settings;
    }

    // ------------------------------------------------------------------ Click tab

    /** Fills a page column with the Click tab. */
    void buildPage(LinearLayout col) {
        // − 96 +
        LinearLayout tempo = Skin.row(ctx, 8);
        tempo.addView(roundButton("−", "Slower", v -> setBpm(settings.bpm - 1)));
        LinearLayout mid = Skin.column(ctx, 0);
        mid.setGravity(Gravity.CENTER_HORIZONTAL);
        bigBpm = Skin.text(ctx, "", 72, Skin.heavy, Skin.INK);
        bigBpm.setLetterSpacing(-0.04f);
        bigBpm.setIncludeFontPadding(false);
        bigBpm.setGravity(Gravity.CENTER);
        mid.addView(bigBpm);
        TextView bpmLabel = Skin.label(ctx, "BPM");
        bpmLabel.setGravity(Gravity.CENTER);
        mid.addView(bpmLabel);
        tempo.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        tempo.addView(roundButton("+", "Faster", v -> setBpm(settings.bpm + 1)));
        col.addView(tempo);

        tempoBar = new SeekBar(ctx);
        tempoBar.setContentDescription("Tempo");
        tempoBar.setMax(ClickSettings.MAX_BPM - ClickSettings.MIN_BPM);
        Skin.seekBar(tempoBar);
        tempoBar.setOnSeekBarChangeListener(new Seek() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) setBpm(ClickSettings.MIN_BPM + p);
            }
        });
        col.addView(tempoBar);

        bigBeats = Skin.row(ctx, 8);
        bigBeats.setGravity(Gravity.CENTER);
        bigBeats.setMinimumHeight(Skin.dp(34));
        col.addView(bigBeats);

        LinearLayout actions = Skin.row(ctx, 10);
        Button start = Skin.primary(new Button(ctx));
        start.setMinHeight(Skin.dp(52));
        start.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        start.setOnClickListener(v -> toggle());
        startButtons.add(start);
        actions.addView(start, weight());
        Button tap = Skin.button(ctx, "Tap tempo", v -> {
            if (settings.tap()) showBpm();
        });
        tap.setMinHeight(Skin.dp(52));
        tap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        actions.addView(tap, weight());
        col.addView(actions);

        col.addView(chipSection("Time signature", ClickSettings.SIGNATURES, sigChips, i -> {
            settings.setSignature(i);
            showChoices();
        }));
        col.addView(chipSection("Sound", ClickSettings.SOUNDS, soundChips, i -> {
            settings.setSound(i);
            showChoices();
        }));

        LinearLayout level = Skin.row(ctx, 8);
        TextView levelLabel = Skin.text(ctx, "Click level", 13, Skin.regular, Skin.BODY2);
        level.addView(levelLabel, new LinearLayout.LayoutParams(Skin.dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        SeekBar levelBar = new SeekBar(ctx);
        levelBar.setContentDescription("Click level");
        levelBar.setMax(100);
        levelBar.setProgress(settings.level);
        Skin.seekBar(levelBar);
        levelValue = Skin.text(ctx, String.valueOf(settings.level), 12, Skin.regular, Skin.INK);
        levelValue.setGravity(Gravity.END);
        levelBar.setOnSeekBarChangeListener(new Seek() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (!fromUser) return;
                settings.setLevel(p);
                levelValue.setText(String.valueOf(p));
            }
        });
        level.addView(levelBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        level.addView(levelValue, new LinearLayout.LayoutParams(Skin.dp(36), ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(level);

        LinearLayout count = Skin.row(ctx, 12);
        count.setBackground(Skin.rounded(Skin.CARD, Skin.RULE, 1, 8));
        count.setPadding(Skin.dp(14), Skin.dp(10), Skin.dp(14), Skin.dp(10));
        LinearLayout texts = Skin.column(ctx, 1);
        texts.addView(Skin.text(ctx, "Count-in", 14, Skin.semi, Skin.INK));
        texts.addView(Skin.hint(ctx, "One bar before the play-along track starts"));
        count.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = new Switch(ctx);
        sw.setContentDescription("Count-in on or off");
        sw.setChecked(settings.countIn);
        sw.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFE4E6E9));
        sw.setTrackTintList(new android.content.res.ColorStateList(
                new int[][] { { android.R.attr.state_checked }, {} }, new int[] { Skin.SIGNAL, 0xFFB9BBBF }));
        sw.setOnCheckedChangeListener((b, on) -> settings.setCountIn(on));
        count.addView(sw);
        col.addView(count);

        showBpm();
        showChoices();
        refresh(true);
    }

    // ------------------------------------------------------------------ quick strip

    /** The Click card of the Play tab's quick strip. */
    View buildQuickCard() {
        LinearLayout card = Skin.column(ctx, 8);
        card.setBackground(Skin.rounded(Skin.CARD, Skin.RULE, 1, 8));
        card.setPadding(Skin.dp(12), Skin.dp(12), Skin.dp(12), Skin.dp(12));
        LinearLayout top = Skin.row(ctx, 0);
        top.addView(Skin.label(ctx, "Click"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        stripBpm = Skin.text(ctx, "", 30, Skin.heavy, Skin.INK);
        stripBpm.setLetterSpacing(-0.03f);
        stripBpm.setIncludeFontPadding(false);
        top.addView(stripBpm);
        card.addView(top);
        stripBeats = Skin.row(ctx, 5);
        card.addView(stripBeats, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Skin.dp(6)));
        Button start = Skin.primary(new Button(ctx));
        start.setMinHeight(Skin.dp(40));
        start.setMinimumHeight(Skin.dp(40));
        start.setOnClickListener(v -> toggle());
        startButtons.add(start);
        card.addView(start);
        showBpm();
        refresh(true);
        return card;
    }

    // ------------------------------------------------------------------ behaviour

    private void toggle() {
        if (ClickSettings.state()[0] != 0) NativeEngine.metronomeStop();
        else NativeEngine.metronomeStart();
        startTicking();
    }

    /** Sets the click tempo from elsewhere (the song player's count-in) and shows it. */
    void applyTempo(int bpm) {
        setBpm(bpm);
    }

    private void setBpm(int bpm) {
        settings.setBpm(bpm);
        showBpm();
    }

    private void showBpm() {
        String s = String.valueOf(settings.bpm);
        if (bigBpm != null) bigBpm.setText(s);
        if (stripBpm != null) stripBpm.setText(s);
        if (tempoBar != null) tempoBar.setProgress(settings.bpm - ClickSettings.MIN_BPM);
    }

    private void showChoices() {
        for (int i = 0; i < sigChips.size(); i++) chipState(sigChips.get(i), i == settings.signature);
        for (int i = 0; i < soundChips.size(); i++) chipState(soundChips.get(i), i == settings.sound);
        refresh(true);
    }

    /** Fast poll while the click runs, so the beat lights follow the audio. */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (refresh(false)) {
                ui.postDelayed(this, 25);
            } else {
                ticking = false;
            }
        }
    };

    /** Call after anything else (play-along count-in) starts the click. */
    void startTicking() {
        if (ticking) return;
        ticking = true;
        // Start/stop take effect at the engine's next buffer.
        ui.postDelayed(tick, 25);
    }

    /** Updates beat lights and Start/Stop. Returns true while the click runs. */
    private boolean refresh(boolean force) {
        long[] s = ClickSettings.state();
        boolean running = s[0] != 0;
        int beat = running ? (int) s[1] : -1;
        int beats = settings.beatsPerBar();
        if (!force && beat == shownBeat && beats == shownBeats && running == shownRunning) return running;
        if (beats != shownBeats || force) rebuildDots(beats);
        shownBeat = beat;
        shownBeats = beats;
        shownRunning = running;
        for (int i = 0; i < beats; i++) {
            boolean on = i == beat;
            int lit = i == 0 ? Skin.SIGNAL : Skin.INK;
            if (bigBeats != null && i < bigBeats.getChildCount()) {
                GradientDrawable d = (GradientDrawable) bigBeats.getChildAt(i).getBackground();
                d.setColor(on ? lit : 0);
            }
            if (stripBeats != null && i < stripBeats.getChildCount()) {
                GradientDrawable d = (GradientDrawable) stripBeats.getChildAt(i).getBackground();
                d.setColor(on ? lit : DOT_OFF);
            }
        }
        for (Button b : startButtons) {
            b.setText(running ? "Stop" : "Start");
            // Running: signal orange, as in the mockup.
            if (running) b.setBackground(Skin.rounded(Skin.SIGNAL, 0, 0, 6));
            else Skin.primary(b);
            b.setTextColor(running ? 0xFFFFFFFF : Skin.PAPER);
        }
        return running;
    }

    private void rebuildDots(int beats) {
        if (bigBeats != null) {
            bigBeats.removeAllViews();
            for (int i = 0; i < beats; i++) {
                int size = Skin.dp(i == 0 ? 30 : 24);
                View dot = new View(ctx);
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setColor(0);
                d.setStroke(Skin.dp(2), i == 0 ? Skin.SIGNAL : CHIP_EDGE);
                dot.setBackground(d);
                bigBeats.addView(dot, new LinearLayout.LayoutParams(size, size));
            }
        }
        if (stripBeats != null) {
            stripBeats.removeAllViews();
            for (int i = 0; i < beats; i++) {
                View bar = new View(ctx);
                bar.setBackground(Skin.rounded(DOT_OFF, 0, 0, 3));
                stripBeats.addView(bar, new LinearLayout.LayoutParams(0, Skin.dp(6), 1));
            }
        }
    }

    void shutdown() {
        ui.removeCallbacks(tick);
        ticking = false;
    }

    // ------------------------------------------------------------------ widgets

    private interface IntPick {
        void pick(int i);
    }

    private View chipSection(String label, String[] items, List<Button> out, IntPick pick) {
        LinearLayout l = Skin.column(ctx, 6);
        l.addView(Skin.label(ctx, label));
        LinearLayout r = Skin.row(ctx, 6);
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            Button b = new Button(ctx);
            b.setText(items[i]);
            b.setAllCaps(false);
            b.setTypeface(Skin.semi);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            b.setMinHeight(Skin.dp(40));
            b.setMinimumHeight(Skin.dp(40));
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setPadding(Skin.dp(14), 0, Skin.dp(14), 0);
            b.setStateListAnimator(null);
            b.setOnClickListener(v -> pick.pick(idx));
            out.add(b);
            r.addView(b);
        }
        l.addView(r);
        return l;
    }

    private static void chipState(Button b, boolean on) {
        b.setBackground(on ? Skin.rounded(Skin.INK, Skin.INK, 1.5f, 6) : Skin.rounded(0, CHIP_EDGE, 1.5f, 6));
        b.setTextColor(on ? Skin.PAPER : Skin.INK);
        b.setSelected(on);
    }

    /** 56 dp round chrome button (tempo − / +). */
    private Button roundButton(String text, String description, View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setContentDescription(description);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        b.setTypeface(Skin.semi);
        b.setTextColor(Skin.INK);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] { android.R.attr.state_pressed }, chrome(true));
        s.addState(new int[] {}, chrome(false));
        b.setBackground(s);
        b.setElevation(Skin.dpf(2));
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(Skin.dp(56), Skin.dp(56)));
        return b;
    }

    private static GradientDrawable chrome(boolean pressed) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setGradientType(GradientDrawable.SWEEP_GRADIENT);
        d.setColors(pressed
                ? new int[] { 0xFFD8D9DB, 0xFF6E737A, 0xFFD8D9DB, 0xFF8F939A, 0xFFD8D9DB, 0xFF6E737A, 0xFFD8D9DB }
                : new int[] { 0xFFF6F7F8, 0xFF868B92, 0xFFF6F7F8, 0xFFA9ADB3, 0xFFF6F7F8, 0xFF868B92, 0xFFF6F7F8 });
        d.setStroke(Math.max(1, Skin.dp(1)), Skin.STEEL_EDGE);
        return d;
    }

    private static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    private abstract static class Seek implements SeekBar.OnSeekBarChangeListener {
        @Override
        public void onStartTrackingTouch(SeekBar s) {}

        @Override
        public void onStopTrackingTouch(SeekBar s) {}
    }
}
